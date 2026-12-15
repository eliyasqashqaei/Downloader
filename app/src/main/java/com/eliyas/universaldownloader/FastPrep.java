package com.eliyas.universaldownloader;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Fast first-run setup of the download engine.
 *
 * The youtubedl-android library unpacks Python (about 42 MB, 1000 files) and ffmpeg
 * (about 78 MB, 180 files) one file at a time with a tiny buffer. On a phone that can
 * take minutes. This class unpacks the same archives into the same folders, in
 * parallel, with large buffers, and then writes the library's own version markers so
 * the library skips its slow unpacking. The result is identical to what the library
 * would produce (files, folders and symlinks).
 */
public final class FastPrep {

    private static final String LIB_PREFS = "youtubedl-android";
    private static final String KEY_PYTHON = "pythonLibVersion";
    private static final String KEY_FFMPEG = "ffmpegLibVersion";

    public interface Progress {
        void onProgress(int percent, String label);
    }

    private static final class Job {
        final File target;
        final File lib;
        final SharedPreferences prefs;
        final String key;
        final String marker;
        File tmp;
        volatile boolean failed = false;

        Job(File target, File lib, SharedPreferences prefs, String key, String marker) {
            this.target = target;
            this.lib = lib;
            this.prefs = prefs;
            this.key = key;
            this.marker = marker;
        }

        boolean needed() {
            if (!lib.isFile() || lib.length() <= 0) return false;
            if (!target.isDirectory()) return true;
            return !String.valueOf(lib.length()).equals(prefs.getString(key, null));
        }
    }

    private FastPrep() {
    }

    /**
     * Make sure Python and ffmpeg are unpacked. Returns quickly when they already are.
     * Safe to call on a background thread.
     */
    public static void prepare(Context app, Progress progress) throws IOException {
        File base = new File(app.getNoBackupFilesDir(), "youtubedl-android");
        File packages = new File(base, "packages");
        SharedPreferences sp = app.getSharedPreferences(LIB_PREFS, Context.MODE_PRIVATE);
        String nativeDir = app.getApplicationInfo().nativeLibraryDir;

        // Markers the library needs at fixed paths inside each unpacked folder.
        Job python = new Job(new File(packages, "python"),
                new File(nativeDir, "libpython.zip.so"), sp, KEY_PYTHON, "usr/etc/tls/cert.pem");
        Job ffmpeg = new Job(new File(packages, "ffmpeg"),
                new File(nativeDir, "libffmpeg.zip.so"), sp, KEY_FFMPEG, "usr/lib/libavcodec.so");

        List<Job> jobs = new ArrayList<>();
        if (python.needed()) jobs.add(python);
        if (ffmpeg.needed()) jobs.add(ffmpeg);
        if (jobs.isEmpty()) return;

        long total = 0;
        for (Job j : jobs) {
            j.tmp = new File(j.target.getParentFile(), j.target.getName() + ".fasttmp");
            deleteRecursive(j.tmp);
            total += sizeOfZip(j.lib);
        }
        if (total <= 0) total = 1;

        final String label = "آماده‌سازی اولیه موتور دانلود (فقط بار اول)";
        final long totalWork = total;
        final AtomicLong done = new AtomicLong();
        final AtomicLong lastReport = new AtomicLong();
        if (progress != null) progress.onProgress(0, label);

        int cores = Runtime.getRuntime().availableProcessors();
        int slices = Math.max(1, Math.min(3, cores - 1));
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(6, jobs.size() * slices));
        List<Future<?>> futures = new ArrayList<>();
        for (final Job job : jobs) {
            for (int s = 0; s < slices; s++) {
                final int slice = s;
                futures.add(pool.submit(() -> {
                    try {
                        extractSlice(job, slice, slices, done, totalWork, progress, label, lastReport);
                    } catch (Throwable t) {
                        job.failed = true;
                        throw t;
                    }
                    return null;
                }));
            }
        }

        Throwable failure = null;
        try {
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (Exception e) {
                    if (failure == null) failure = e.getCause() == null ? e : e.getCause();
                }
            }
        } finally {
            pool.shutdownNow();
        }

        // Install only jobs that finished completely and passed the sanity check.
        // The version marker is written last, so the library re-unpacks any job that
        // failed here instead of using a half-unpacked folder.
        for (Job j : jobs) {
            if (j.failed) {
                deleteRecursive(j.tmp);
                if (failure == null) failure = new IOException("Unpacking failed");
                continue;
            }
            deleteRecursive(j.target);
            if (!j.tmp.renameTo(j.target)) {
                deleteRecursive(j.tmp);
                if (failure == null) failure = new IOException("Cannot move unpacked files");
                continue;
            }
            if (!new File(j.target, j.marker).exists()) {
                deleteRecursive(j.target);
                if (failure == null) failure = new IOException("Unpacked folder is incomplete");
                continue;
            }
            j.prefs.edit().putString(j.key, String.valueOf(j.lib.length())).commit();
        }
        if (failure != null) {
            throw failure instanceof IOException ? (IOException) failure : new IOException(failure);
        }
        if (progress != null) progress.onProgress(100, label);
    }

    private static void extractSlice(Job job, int slice, int slices, AtomicLong done, long total,
                                     Progress progress, String label, AtomicLong lastReport) throws IOException {
        File target = job.tmp.getCanonicalFile();
        try (ZipFile zf = new ZipFile(job.lib)) {
            Enumeration<ZipArchiveEntry> entries = zf.getEntries();
            int index = 0;
            while (entries.hasMoreElements()) {
                ZipArchiveEntry e = entries.nextElement();
                if (index++ % slices != slice) continue;
                extractEntry(zf, e, target, done);
                report(progress, done, total, lastReport, label);
            }
        }
    }

    private static void extractEntry(ZipFile zf, ZipArchiveEntry e, File target, AtomicLong done) throws IOException {
        String name = e.getName();
        File dest = new File(target, name);
        if (!dest.getCanonicalPath().startsWith(target.getPath() + File.separator)) {
            throw new IOException("Bad zip entry: " + name);
        }
        if (e.isDirectory()) {
            if (!dest.isDirectory() && !dest.mkdirs() && !dest.isDirectory()) {
                throw new IOException("Cannot create folder: " + dest);
            }
            return;
        }
        File parent = dest.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("Cannot create folder: " + parent);
        }
        if (e.isUnixSymlink()) {
            String linkTarget;
            try (InputStream in = zf.getInputStream(e)) {
                linkTarget = readSmallText(in);
            }
            try {
                Os.symlink(linkTarget, dest.getAbsolutePath());
            } catch (ErrnoException ex) {
                throw new IOException("Cannot create symlink " + dest + ": " + ex.getMessage(), ex);
            }
            done.addAndGet(Math.max(0, e.getSize()));
            return;
        }
        long written = 0;
        byte[] buf = new byte[256 * 1024];
        try (InputStream in = new BufferedInputStream(zf.getInputStream(e), 256 * 1024);
             OutputStream out = new BufferedOutputStream(new FileOutputStream(dest), 256 * 1024)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                written += n;
            }
        }
        done.addAndGet(written);
    }

    private static void report(Progress progress, AtomicLong done, long total, AtomicLong lastReport, String label) {
        if (progress == null) return;
        long now = SystemClock.uptimeMillis();
        long prev = lastReport.get();
        if (now - prev < 120) return;
        if (!lastReport.compareAndSet(prev, now)) return;
        int pct = (int) Math.min(99, done.get() * 100 / total);
        progress.onProgress(pct, label);
    }

    private static String readSmallText(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > 4096) break;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
    }

    private static long sizeOfZip(File f) {
        long sum = 0;
        try (ZipFile zf = new ZipFile(f)) {
            Enumeration<ZipArchiveEntry> entries = zf.getEntries();
            while (entries.hasMoreElements()) {
                ZipArchiveEntry e = entries.nextElement();
                if (!e.isDirectory() && e.getSize() > 0) sum += e.getSize();
            }
        } catch (Throwable ignored) {
            return f.length();
        }
        return sum > 0 ? sum : f.length();
    }

    static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}

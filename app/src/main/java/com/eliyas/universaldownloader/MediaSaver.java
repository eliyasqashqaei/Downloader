package com.eliyas.universaldownloader;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/** Copies a finished download into the public Movies or Music folder. */
public final class MediaSaver {

    public static final String SUBFOLDER = "UniversalDownloader";

    public static final class Saved {
        public Uri uri;       // MediaStore uri on Android 10+
        public String path;   // real path on Android 7-9
        public String name;
        public String mime;
        public boolean audio;
        public long size;

        public String storedUri() {
            if (uri != null) return uri.toString();
            if (path != null) return Uri.fromFile(new File(path)).toString();
            return "";
        }
    }

    private MediaSaver() {
    }

    public static Saved save(Context context, File src, String name, String mime, boolean audio) throws IOException {
        String safeName = sanitize(name);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return saveWithMediaStore(context, src, safeName, mime, audio);
        }
        return saveLegacy(context, src, safeName, mime, audio);
    }

    private static Saved saveWithMediaStore(Context context, File src, String name, String mime, boolean audio) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        Uri collection = audio
                ? MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                : MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String relativePath = (audio ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_MOVIES) + "/" + SUBFOLDER;

        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        Uri uri = resolver.insert(collection, values);
        if (uri == null) {
            throw new IOException("MediaStore insert failed");
        }
        long copied;
        try (InputStream in = new FileInputStream(src); OutputStream out = resolver.openOutputStream(uri)) {
            if (out == null) throw new IOException("Cannot open output stream");
            copied = copy(in, out);
        } catch (IOException e) {
            try {
                resolver.delete(uri, null, null);
            } catch (Exception ignored) {
            }
            throw e;
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        resolver.update(uri, done, null, null);

        Saved saved = new Saved();
        saved.uri = uri;
        saved.name = name;
        saved.mime = mime;
        saved.audio = audio;
        saved.size = copied;
        return saved;
    }

    private static Saved saveLegacy(Context context, File src, String name, String mime, boolean audio) throws IOException {
        File base = Environment.getExternalStoragePublicDirectory(
                audio ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_MOVIES);
        File dir = new File(base, SUBFOLDER);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Cannot create folder: " + dir.getAbsolutePath());
        }
        File dst = uniqueFile(dir, name);
        long copied;
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            copied = copy(in, out);
        }
        MediaScannerConnection.scanFile(context,
                new String[]{dst.getAbsolutePath()}, new String[]{mime}, null);

        Saved saved = new Saved();
        saved.path = dst.getAbsolutePath();
        saved.name = dst.getName();
        saved.mime = mime;
        saved.audio = audio;
        saved.size = copied;
        return saved;
    }

    private static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            f = new File(dir, stem + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(dir, System.currentTimeMillis() + ext);
    }

    private static String sanitize(String name) {
        String s = name.replace('/', '_').replace('\\', '_').replace('\0', '_').trim();
        if (s.isEmpty()) s = "download_" + System.currentTimeMillis();
        return s;
    }

    private static long copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            total += n;
        }
        out.flush();
        return total;
    }

    /** Convert a stored uri string (content:// or file://) to a shareable content uri. */
    public static Uri toContentUri(Context context, String stored) {
        if (stored == null || stored.isEmpty()) return null;
        try {
            Uri u = Uri.parse(stored);
            String scheme = u.getScheme();
            if ("content".equals(scheme)) return u;
            if ("file".equals(scheme) && u.getPath() != null) {
                return FileProvider.getUriForFile(context,
                        context.getPackageName() + ".fileprovider", new File(u.getPath()));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public static String mimeForExt(String ext) {
        String e = ext == null ? "" : ext.toLowerCase(Locale.US);
        switch (e) {
            case "mp4":
            case "m4v":
                return "video/mp4";
            case "webm":
                return "video/webm";
            case "mkv":
                return "video/x-matroska";
            case "3gp":
                return "video/3gpp";
            case "mov":
                return "video/quicktime";
            case "mp3":
                return "audio/mpeg";
            case "m4a":
                return "audio/mp4";
            case "aac":
                return "audio/aac";
            case "opus":
                return "audio/opus";
            case "ogg":
            case "oga":
                return "audio/ogg";
            case "wav":
                return "audio/wav";
            case "flac":
                return "audio/flac";
            default:
                return "application/octet-stream";
        }
    }

    public static boolean isAudioExt(String ext) {
        String e = ext == null ? "" : ext.toLowerCase(Locale.US);
        return e.equals("mp3") || e.equals("m4a") || e.equals("aac") || e.equals("opus")
                || e.equals("ogg") || e.equals("oga") || e.equals("wav") || e.equals("flac");
    }
}

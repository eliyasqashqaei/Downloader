package com.eliyas.universaldownloader;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Updates the yt-dlp binary from the official GitHub releases.
 *
 * This replaces the library's updater on purpose: the library updater has no network
 * timeouts (it can hang for minutes on a blocked or slow network) and it deletes the
 * installed binary before copying the new one. Here every request has a timeout, the
 * download is checked and replaced atomically, and the automatic check runs fully in
 * the background without ever blocking a download.
 */
public final class EngineUpdater {

    public static final String BUNDLED_VERSION = "2025.11.12";

    private static final String LIB_PREFS = "youtubedl-android";
    private static final String KEY_TAG = "dlpVersion";
    private static final String KEY_NAME = "dlpVersionName";
    private static final String CHECK_PREFS = "engine_prefs";
    private static final String KEY_LAST_CHECK = "last_update_check";

    private static final String API_URL = "https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest";
    private static final long CHECK_INTERVAL_MS = 24L * 3600L * 1000L;
    private static final long RETRY_FAILED_MS = 4L * 3600L * 1000L;
    private static final long MAX_BINARY_BYTES = 40L * 1024 * 1024;
    private static final String USER_AGENT = "UniversalDownloader-Android";

    private static volatile boolean autoRunning = false;

    private EngineUpdater() {
    }

    /** Installed yt-dlp version (updated or bundled). */
    public static String version(Context app) {
        String v = app.getApplicationContext().getSharedPreferences(LIB_PREFS, Context.MODE_PRIVATE)
                .getString(KEY_TAG, null);
        return (v == null || v.isEmpty()) ? BUNDLED_VERSION : v;
    }

    /**
     * Check GitHub for a newer yt-dlp and install it. Returns true when a new binary
     * was installed, false when the installed one is already current.
     */
    public static boolean updateNow(Context app) throws Exception {
        Context a = app.getApplicationContext();
        File ytdlpDir = new File(new File(a.getNoBackupFilesDir(), "youtubedl-android"), "yt-dlp");
        File binary = new File(ytdlpDir, "yt-dlp");
        SharedPreferences libPrefs = a.getSharedPreferences(LIB_PREFS, Context.MODE_PRIVATE);
        String current = libPrefs.getString(KEY_TAG, null);

        String json = httpGetString(API_URL, 8000, 10000);
        JSONObject rel = new JSONObject(json);
        String tag = rel.optString("tag_name", "").trim();
        String name = rel.optString("name", tag).trim();
        if (tag.isEmpty()) throw new IOException("No release tag in GitHub response");
        if (tag.equals(current) && binary.isFile()) return false;

        String url = "";
        JSONArray assets = rel.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset != null && "yt-dlp".equals(asset.optString("name", ""))) {
                    url = asset.optString("browser_download_url", "");
                    break;
                }
            }
        }
        if (url.isEmpty()) throw new IOException("No yt-dlp asset in GitHub release");

        if (!ytdlpDir.isDirectory() && !ytdlpDir.mkdirs()) {
            throw new IOException("Cannot create engine folder");
        }
        File tmp = new File(ytdlpDir, "yt-dlp.download." + System.currentTimeMillis());
        try {
            downloadToFile(url, tmp, MAX_BINARY_BYTES);
            if (tmp.length() < 500 * 1024 || !looksLikeZipApp(tmp)) {
                throw new IOException("Downloaded yt-dlp file is not valid");
            }
            if (!tmp.renameTo(binary)) {
                //noinspection ResultOfMethodCallIgnored
                binary.delete();
                if (!tmp.renameTo(binary)) throw new IOException("Cannot install yt-dlp");
            }
        } finally {
            if (tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
        libPrefs.edit().putString(KEY_TAG, tag).putString(KEY_NAME, name).apply();
        return true;
    }

    /** Manual update from the UI button. Throws on failure. */
    public static boolean manualUpdate(Context context) throws Exception {
        Context app = context.getApplicationContext();
        try {
            boolean changed = updateNow(app);
            markChecked(app, true);
            return changed;
        } catch (Exception e) {
            markChecked(app, false);
            throw e;
        }
    }

    /**
     * Background check, at most once per day (retry after 4 hours when it fails).
     * Never blocks anything; when GitHub is unreachable it fails quietly.
     */
    public static void autoUpdateAsync(final Context context) {
        final Context app = context.getApplicationContext();
        if (autoRunning) return;
        SharedPreferences sp = app.getSharedPreferences(CHECK_PREFS, Context.MODE_PRIVATE);
        long last = sp.getLong(KEY_LAST_CHECK, 0L);
        if (System.currentTimeMillis() - last < CHECK_INTERVAL_MS) return;
        autoRunning = true;
        Thread t = new Thread(() -> {
            boolean ok = false;
            try {
                updateNow(app);
                ok = true;
            } catch (Throwable ignored) {
                // offline, GitHub blocked, timeout, ...
            }
            markChecked(app, ok);
            autoRunning = false;
        }, "engine-auto-update");
        t.setDaemon(true);
        t.start();
    }

    private static void markChecked(Context app, boolean success) {
        long now = System.currentTimeMillis();
        long value = success ? now : now - CHECK_INTERVAL_MS + RETRY_FAILED_MS;
        app.getSharedPreferences(CHECK_PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_CHECK, value).apply();
    }

    private static boolean looksLikeZipApp(File f) {
        byte[] head = new byte[8192];
        int n = 0;
        try (InputStream in = new BufferedInputStream(new java.io.FileInputStream(f), 8192)) {
            int r;
            while (n < head.length && (r = in.read(head, n, head.length - n)) > 0) n += r;
        } catch (IOException e) {
            return false;
        }
        for (int i = 0; i + 4 <= n; i++) {
            if (head[i] == 'P' && head[i + 1] == 'K' && head[i + 2] == 3 && head[i + 3] == 4) return true;
        }
        return false;
    }

    private static HttpURLConnection open(String url, int connectMs, int readMs) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        return conn;
    }

    private static String httpGetString(String url, int connectMs, int readMs) throws IOException {
        HttpURLConnection conn = open(url, connectMs, readMs);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            try (InputStream in = conn.getInputStream()) {
                byte[] data = readAll(in, 4 * 1024 * 1024);
                return new String(data, StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static void downloadToFile(String url, File dst, long maxBytes) throws IOException {
        HttpURLConnection conn = open(url, 8000, 15000);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            long limit = maxBytes;
            long declared = conn.getContentLengthLong();
            if (declared > 0 && declared <= maxBytes) limit = declared + 1024 * 1024;
            long total = 0;
            byte[] buf = new byte[64 * 1024];
            try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(dst)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > limit) throw new IOException("Download too large");
                    out.write(buf, 0, n);
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readAll(InputStream in, int max) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > max) throw new IOException("Response too large");
        }
        return out.toByteArray();
    }
}

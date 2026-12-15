package com.eliyas.universaldownloader;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import com.yausername.ffmpeg.FFmpeg;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import com.yausername.youtubedl_android.YoutubeDLResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

import kotlin.Unit;
import kotlin.jvm.functions.Function3;

/**
 * Download engine.
 * Uses yt-dlp + Python + ffmpeg bundled inside the app (youtubedl-android).
 * Spotify links are resolved to "title + artist" and searched on YouTube.
 */
public final class Downloader {

    private static final String BUNDLED_YTDLP_VERSION = "2025.11.12";
    private static final String ENGINE_PREFS = "engine_prefs";
    private static final String KEY_LAST_UPDATE_CHECK = "last_update_check";

    private static volatile boolean initialized = false;

    public interface Listener {
        void onStatus(String message);

        void onProgress(float progress, long etaSeconds, String line);

        void onSuccess(MediaSaver.Saved file);

        void onError(String userMessage, String detail);

        void onCanceled();
    }

    public static class UserException extends Exception {
        public UserException(String message) {
            super(message);
        }
    }

    private Downloader() {
    }

    /** Prepare yt-dlp, Python and ffmpeg. Safe to call from any thread. */
    public static synchronized void ensureInit(Context context, Listener listener) throws Exception {
        if (initialized) return;
        Context app = context.getApplicationContext();
        try {
            if (listener != null) listener.onStatus(app.getString(R.string.status_preparing));
            YoutubeDL.getInstance().init(app);
            try {
                FFmpeg.getInstance().init(app);
            } catch (Throwable ignored) {
                // ffmpeg is optional for pure video downloads
            }
            maybeAutoUpdate(app);
            initialized = true;
        } catch (Throwable t) {
            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
            throw new Exception(msg, t);
        }
    }

    /**
     * Refresh yt-dlp at most once a day so YouTube and other sites keep working.
     * Gives up waiting after 20 seconds and continues with the bundled version.
     */
    private static void maybeAutoUpdate(Context app) {
        SharedPreferences sp = app.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE);
        long last = sp.getLong(KEY_LAST_UPDATE_CHECK, 0L);
        if (System.currentTimeMillis() - last < 24L * 3600L * 1000L) return;
        Thread t = new Thread(() -> {
            try {
                YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel._STABLE);
            } catch (Throwable ignored) {
            }
        }, "ytdlp-auto-update");
        t.setDaemon(true);
        t.start();
        try {
            t.join(20000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        sp.edit().putLong(KEY_LAST_UPDATE_CHECK, System.currentTimeMillis()).apply();
    }

    /** Manual update from the UI. Returns true if a newer yt-dlp was installed. */
    public static boolean updateEngine(Context context) throws Exception {
        Context app = context.getApplicationContext();
        ensureInit(app, null);
        YoutubeDL.UpdateStatus status = YoutubeDL.getInstance()
                .updateYoutubeDL(app, YoutubeDL.UpdateChannel._STABLE);
        app.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_UPDATE_CHECK, System.currentTimeMillis()).apply();
        return status == YoutubeDL.UpdateStatus.DONE;
    }

    public static String engineVersion(Context context) {
        try {
            String v = YoutubeDL.getInstance().version(context);
            if (v != null && !v.isEmpty()) return v;
        } catch (Throwable ignored) {
        }
        return BUNDLED_YTDLP_VERSION;
    }

    /** Run one download on the calling (background) thread. */
    public static void download(Context context, String rawUrl, boolean audioOnly,
                                String height, String audioFormat, String processId,
                                Listener listener) {
        Context app = context.getApplicationContext();
        File tmp = null;
        try {
            ensureInit(app, listener);
            String url = rawUrl.trim();

            String spotifyId = spotifyTrackId(url);
            if (spotifyId != null) {
                if (spotifyId.isEmpty()) {
                    throw new UserException(app.getString(R.string.err_spotify_not_track));
                }
                listener.onStatus(app.getString(R.string.status_spotify));
                String query = spotifySearchQuery(app, spotifyId);
                listener.onStatus(app.getString(R.string.status_spotify_search, query));
                url = "ytsearch1:" + query;
            }

            File base = app.getExternalFilesDir(null);
            if (base == null) base = app.getFilesDir();
            tmp = new File(base, "work/" + processId);
            deleteRecursive(tmp);
            if (!tmp.mkdirs() && !tmp.isDirectory()) {
                throw new IOException("Cannot create temp folder");
            }

            YoutubeDLRequest request = new YoutubeDLRequest(url);
            request.addOption("-o", new File(tmp, "%(title).100s.%(ext)s").getAbsolutePath());
            request.addOption("--no-playlist");
            request.addOption("--no-mtime");
            request.addOption("--retries", "3");
            request.addOption("--fragment-retries", "3");

            if (audioOnly) {
                request.addOption("-f", "bestaudio/best");
                request.addOption("-x");
                request.addOption("--audio-format", audioFormat);
                request.addOption("--audio-quality", "0");
                request.addOption("--embed-metadata");
            } else {
                if (height == null || height.isEmpty() || "best".equals(height)) {
                    request.addOption("-f", "bv*+ba/b");
                } else {
                    request.addOption("-S", "res:" + height + ",ext:mp4:m4a");
                    request.addOption("-f", "bv*+ba/b");
                }
                request.addOption("--merge-output-format", "mp4");
            }

            Function3<Float, Long, String, Unit> callback = new Function3<Float, Long, String, Unit>() {
                @Override
                public Unit invoke(Float progress, Long eta, String line) {
                    listener.onProgress(progress == null ? -1f : progress,
                            eta == null ? -1L : eta, line == null ? "" : line);
                    return Unit.INSTANCE;
                }
            };

            YoutubeDLResponse response = YoutubeDL.getInstance().execute(request, processId, true, callback);

            File output = pickOutput(tmp);
            if (output == null) {
                throw new YouTubeFailure("No output file was created.\n" + tail(response.getOut()));
            }

            String ext = extension(output.getName());
            String mime = MediaSaver.mimeForExt(ext);
            boolean isAudio = audioOnly || MediaSaver.isAudioExt(ext);

            listener.onStatus(app.getString(R.string.status_saving));
            MediaSaver.Saved saved = MediaSaver.save(app, output, output.getName(), mime, isAudio);
            deleteRecursive(tmp);
            listener.onSuccess(saved);
        } catch (UserException e) {
            deleteRecursive(tmp);
            listener.onError(e.getMessage(), null);
        } catch (YoutubeDL.CanceledException e) {
            deleteRecursive(tmp);
            listener.onCanceled();
        } catch (Throwable t) {
            deleteRecursive(tmp);
            String detail = t.getMessage() == null ? t.toString() : t.getMessage();
            listener.onError(classifyError(app, detail), detail);
        }
    }

    private static String classifyError(Context app, String detail) {
        String d = detail.toLowerCase(Locale.US);
        if (d.contains("sign in to confirm") || d.contains("not a bot") || d.contains("confirm you")
                || d.contains("po_token") || (d.contains("login required") && d.contains("youtube"))) {
            return app.getString(R.string.err_youtube_block);
        }
        if (d.contains("unsupported url") || d.contains("no suitable extractor")
                || d.contains("is not a valid url")) {
            return app.getString(R.string.err_unsupported);
        }
        if (d.contains("private video") || d.contains("login required") || d.contains("requires authentication")
                || d.contains("cookies") || d.contains("members-only") || d.contains("age-restricted")
                || d.contains("confirm your age")) {
            return app.getString(R.string.err_private);
        }
        if (d.contains("video unavailable") || d.contains("this video is unavailable")
                || d.contains("content isn't available") || d.contains("has been removed")
                || d.contains("does not exist") || d.contains("404") || d.contains("not found")) {
            return app.getString(R.string.err_unavailable);
        }
        if (d.contains("unable to download webpage") || d.contains("failed to resolve")
                || d.contains("getaddrinfo") || d.contains("timed out") || d.contains("timeout")
                || d.contains("connection") || d.contains("network is unreachable")
                || d.contains("ssl") || d.contains("unable to connect")) {
            return app.getString(R.string.err_network);
        }
        return app.getString(R.string.err_unknown);
    }

    private static final class YouTubeFailure extends Exception {
        YouTubeFailure(String message) {
            super(message);
        }
    }

    private static File pickOutput(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return null;
        File best = null;
        for (File f : files) {
            if (!f.isFile() || f.length() == 0) continue;
            String n = f.getName().toLowerCase(Locale.US);
            if (n.endsWith(".part") || n.endsWith(".ytdl") || n.endsWith(".temp")
                    || n.endsWith(".tmp") || n.startsWith(".")) {
                continue;
            }
            if (best == null || f.length() > best.length()) best = f;
        }
        return best;
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1);
    }

    private static String tail(String text) {
        if (text == null) return "";
        String t = text.trim();
        if (t.length() <= 800) return t;
        return t.substring(t.length() - 800);
    }

    public static void deleteRecursive(File file) {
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

    // ---------------------------------------------------------------- Spotify

    /**
     * Returns null when the link is not Spotify, "" when it is a Spotify link that is
     * not a single track (album, playlist, ...), or the track id.
     */
    static String spotifyTrackId(String url) {
        if (url == null) return null;
        String lower = url.trim();
        if (lower.startsWith("spotify:track:")) {
            return cleanSpotifyId(lower.substring("spotify:track:".length()));
        }
        Uri uri;
        try {
            uri = Uri.parse(lower);
        } catch (Exception e) {
            return null;
        }
        String host = uri.getHost();
        if (host == null) return null;
        host = host.toLowerCase(Locale.US);
        if (!host.contains("spotify.com") && !host.equals("spoti.fi")) return null;
        List<String> segments = uri.getPathSegments();
        if (segments != null) {
            for (int i = 0; i < segments.size() - 1; i++) {
                if ("track".equalsIgnoreCase(segments.get(i))) {
                    String id = cleanSpotifyId(segments.get(i + 1));
                    if (!id.isEmpty()) return id;
                }
            }
        }
        return "";
    }

    private static String cleanSpotifyId(String raw) {
        if (raw == null) return "";
        String id = raw.trim();
        int q = id.indexOf('?');
        if (q >= 0) id = id.substring(0, q);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Read track title and artists from the public Spotify embed page, then build a YouTube search query. */
    private static String spotifySearchQuery(Context app, String trackId) throws UserException {
        String title = null;
        String artists = "";
        try {
            String html = httpGet("https://open.spotify.com/embed/track/" + trackId
                    + "?utm_source=generator&theme=0");
            String marker = "<script id=\"__NEXT_DATA__\" type=\"application/json\">";
            int start = html.indexOf(marker);
            if (start >= 0) {
                start += marker.length();
                int end = html.indexOf("</script>", start);
                if (end > start) {
                    JSONObject root = new JSONObject(html.substring(start, end));
                    JSONObject entity = root.optJSONObject("props")
                            .optJSONObject("pageProps")
                            .optJSONObject("state")
                            .optJSONObject("data")
                            .optJSONObject("entity");
                    if (entity != null) {
                        title = entity.optString("name", null);
                        JSONArray arr = entity.optJSONArray("artists");
                        StringBuilder sb = new StringBuilder();
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject a = arr.optJSONObject(i);
                                if (a == null) continue;
                                String name = a.optString("name", "");
                                if (name.isEmpty()) continue;
                                if (sb.length() > 0) sb.append(", ");
                                sb.append(name);
                            }
                        }
                        artists = sb.toString();
                    }
                }
            }
        } catch (Exception ignored) {
        }

        if (title == null || title.trim().isEmpty()) {
            // Fallback: oEmbed endpoint
            try {
                String json = httpGet("https://open.spotify.com/oembed?url="
                        + URLEncoder.encode("https://open.spotify.com/track/" + trackId, "UTF-8"));
                JSONObject o = new JSONObject(json);
                title = o.optString("title", null);
            } catch (Exception ignored) {
            }
        }

        if (title == null || title.trim().isEmpty()) {
            throw new UserException(app.getString(R.string.err_spotify_meta));
        }
        title = title.trim();
        if (artists.isEmpty()) return title;
        return title + " " + artists;
    }

    private static String httpGet(String urlString) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlString).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
        conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        int code = conn.getResponseCode();
        InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (stream == null) throw new IOException("HTTP " + code);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            char[] buf = new char[8192];
            int n;
            while ((n = reader.read(buf)) > 0) sb.append(buf, 0, n);
        }
        conn.disconnect();
        if (code >= 400) throw new IOException("HTTP " + code);
        return sb.toString();
    }
}

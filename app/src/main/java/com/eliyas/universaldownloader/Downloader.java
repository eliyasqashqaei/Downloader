package com.eliyas.universaldownloader;

import android.content.Context;

import com.yausername.ffmpeg.FFmpeg;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import com.yausername.youtubedl_android.YoutubeDLResponse;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

import kotlin.Unit;
import kotlin.jvm.functions.Function3;

/**
 * Download engine.
 *
 * yt-dlp, Python and ffmpeg are bundled in the app (youtubedl-android). The engine is
 * prepared as soon as the app process starts (see {@link App}), so a download can begin
 * right away. Spotify links are resolved to a song (title + artist) and the same song
 * is downloaded from YouTube, or from SoundCloud when YouTube fails.
 */
public final class Downloader {

    private static final String PROGRESS_TEMPLATE =
            "download:UDLP|%(progress.status)s|%(progress.downloaded_bytes)s|"
                    + "%(progress.total_bytes)s|%(progress.total_bytes_estimate)s|%(progress.speed)s";

    private static volatile boolean initialized = false;
    private static volatile boolean warming = false;
    private static final CopyOnWriteArrayList<Listener> initListeners = new CopyOnWriteArrayList<>();

    public interface Listener {
        void onStatus(String message);

        void onProgress(ProgressTracker.Update update);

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

    public static boolean isReady() {
        return initialized;
    }

    /** Installed yt-dlp version (updated or bundled). */
    public static String engineVersion(Context context) {
        return EngineUpdater.version(context);
    }

    /** Listen to engine warm-up messages while the UI is visible. */
    public static void addInitListener(Listener l) {
        if (l != null && !initListeners.contains(l)) initListeners.add(l);
    }

    public static void removeInitListener(Listener l) {
        initListeners.remove(l);
    }

    private static void broadcastStatus(String message) {
        for (Listener l : initListeners) {
            try {
                l.onStatus(message);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Start preparing the engine as early as possible. Called from Application.onCreate
     * and from the main screen. Does not block the caller.
     */
    public static void warmUpAsync(Context context) {
        final Context app = context.getApplicationContext();
        if (initialized || warming) return;
        warming = true;
        Thread t = new Thread(() -> {
            try {
                ensureInit(app, null);
                prewarmProcess();
            } catch (Throwable ignored) {
            } finally {
                warming = false;
            }
            // Check for a newer yt-dlp in the background, never in the download path.
            EngineUpdater.autoUpdateAsync(app);
        }, "engine-warmup");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Prepare yt-dlp, Python and ffmpeg. Safe to call from any thread; only the first
     * call does work, all other calls wait for it and then return at once.
     */
    public static synchronized void ensureInit(Context context, Listener listener) throws Exception {
        if (initialized) return;
        Context app = context.getApplicationContext();
        try {
            if (listener != null) listener.onStatus(app.getString(R.string.status_preparing));
            FastPrep.Progress progress = (percent, label) -> {
                String msg = app.getString(R.string.status_warm, Ui.fa(String.valueOf(percent)) + "٪");
                if (listener != null) listener.onStatus(msg);
                broadcastStatus(msg);
            };
            try {
                FastPrep.prepare(app, progress);
            } catch (Throwable ignored) {
                // Our fast unpacking failed (for example disk full). The library will
                // unpack the files itself, slower but with the same result.
            }
            String starting = app.getString(R.string.status_starting_engine);
            if (listener != null) listener.onStatus(starting);
            broadcastStatus(starting);
            YoutubeDL.getInstance().init(app);
            try {
                FFmpeg.getInstance().init(app);
            } catch (Throwable ignored) {
                // ffmpeg is optional for single-file video downloads
            }
            initialized = true;
            broadcastStatus(app.getString(R.string.engine_ready));
        } catch (Throwable t) {
            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
            throw new Exception(msg, t);
        }
    }

    /** Run yt-dlp once so Python modules and the binary are already in memory cache. */
    private static void prewarmProcess() {
        try {
            YoutubeDLRequest req = new YoutubeDLRequest(new ArrayList<String>());
            req.addOption("--version");
            YoutubeDL.getInstance().execute(req, "prewarm", null);
        } catch (Throwable ignored) {
        }
    }

    /** Run one download on the calling (background) thread. */
    public static void download(Context context, String rawUrl, boolean audioOnly,
                                String height, String audioFormat, String processId,
                                Listener listener) {
        final Context app = context.getApplicationContext();
        File tmp = null;
        ProgressTracker tracker = new ProgressTracker(audioOnly, audioFormat, listener::onProgress);
        try {
            tracker.setPhase(ProgressTracker.PHASE_PREPARING, null);
            listener.onStatus(app.getString(R.string.status_preparing));
            ensureInit(app, listener);

            String url = rawUrl.trim();
            String soundcloudQuery = null;
            Spotify.Track spotifyTrack = null;

            if (Spotify.looksLikeSpotify(url)) {
                tracker.setPhase(ProgressTracker.PHASE_SEARCH, null);
                listener.onStatus(app.getString(R.string.status_spotify));
                String expanded = Spotify.expandShortLink(url);
                Spotify.Link link = Spotify.parseLink(expanded == null ? url : expanded);
                if (link == null || link.kind == 0) {
                    throw new UserException(app.getString(R.string.err_spotify_not_track));
                }
                try {
                    spotifyTrack = Spotify.fetch(app, link);
                } catch (Exception e) {
                    throw new UserException(app.getString(R.string.err_spotify_meta));
                }
                if (spotifyTrack.listKind == Spotify.KIND_PLAYLIST) {
                    listener.onStatus(app.getString(R.string.status_spotify_playlist_first,
                            spotifyTrack.listName, spotifyTrack.title, spotifyTrack.artists));
                } else if (spotifyTrack.listKind == Spotify.KIND_ALBUM) {
                    listener.onStatus(app.getString(R.string.status_spotify_album_first,
                            spotifyTrack.listName, spotifyTrack.title, spotifyTrack.artists));
                } else {
                    listener.onStatus(app.getString(R.string.status_spotify_info,
                            spotifyTrack.title, spotifyTrack.artists.isEmpty() ? "—" : spotifyTrack.artists));
                }

                String query = spotifyTrack.query();
                listener.onStatus(app.getString(R.string.status_spotify_search, query));
                String youtubeUrl = pickYouTube(app, query, spotifyTrack, processId, listener);
                if (youtubeUrl == null) {
                    url = "ytsearch1:" + query;
                } else {
                    url = youtubeUrl;
                    listener.onStatus(app.getString(R.string.status_spotify_pick, spotifyTrack.title, spotifyTrack.artists));
                }
                if (audioOnly) soundcloudQuery = query;
            }

            MediaSaver.Saved saved = null;
            Throwable firstFailure = null;
            tmp = makeWorkDir(app, processId);
            try {
                saved = attempt(app, url, audioOnly, height, audioFormat, processId, tmp, tracker, listener);
            } catch (YoutubeDL.CanceledException e) {
                throw e;
            } catch (UserException e) {
                throw e;
            } catch (Throwable t) {
                firstFailure = t;
            }

            // Spotify fallback: if YouTube failed, try the same song on SoundCloud.
            if (saved == null && soundcloudQuery != null) {
                deleteRecursive(tmp);
                tmp = null;
                tracker.reset(ProgressTracker.PHASE_SEARCH);
                listener.onStatus(app.getString(R.string.status_spotify_fallback));
                String scUrl = pickSoundCloud(app, soundcloudQuery, spotifyTrack, processId);
                if (scUrl == null) scUrl = "scsearch1:" + soundcloudQuery;
                {
                    tmp = makeWorkDir(app, processId);
                    try {
                        saved = attempt(app, scUrl, audioOnly, height, audioFormat, processId, tmp, tracker, listener);
                        firstFailure = null;
                    } catch (YoutubeDL.CanceledException e) {
                        throw e;
                    } catch (Throwable t2) {
                        String d1 = messageOf(firstFailure);
                        String d2 = messageOf(t2);
                        throw new Exception(d1 + "\n---\n" + d2);
                    }
                }
            }
            if (saved == null) {
                if (firstFailure instanceof Exception) throw (Exception) firstFailure;
                throw new Exception(messageOf(firstFailure));
            }
            deleteRecursive(tmp);
            tmp = null;
            listener.onSuccess(saved);
        } catch (UserException e) {
            deleteRecursive(tmp);
            listener.onError(e.getMessage(), null);
        } catch (YoutubeDL.CanceledException e) {
            deleteRecursive(tmp);
            listener.onCanceled();
        } catch (Throwable t) {
            deleteRecursive(tmp);
            String detail = messageOf(t);
            listener.onError(classifyError(app, detail), detail);
        }
    }

    private static File makeWorkDir(Context app, String processId) throws IOException {
        File base = app.getExternalFilesDir(null);
        if (base == null) base = app.getFilesDir();
        File tmp = new File(base, "work/" + processId);
        deleteRecursive(tmp);
        if (!tmp.mkdirs() && !tmp.isDirectory()) {
            throw new IOException("Cannot create temp folder");
        }
        return tmp;
    }

    /** One yt-dlp download into tmp, then save the result into Movies/Music. */
    private static MediaSaver.Saved attempt(Context app, String url, boolean audioOnly,
                                            String height, String audioFormat, String processId,
                                            File tmp, ProgressTracker tracker, Listener listener) throws Exception {
        YoutubeDLRequest request = new YoutubeDLRequest(url);
        request.addOption("-o", new File(tmp, "%(title).100s.%(ext)s").getAbsolutePath());
        request.addOption("--no-playlist");
        request.addOption("--no-mtime");
        request.addOption("--retries", "3");
        request.addOption("--fragment-retries", "3");
        request.addOption("--newline");
        request.addOption("--progress-template", PROGRESS_TEMPLATE);
        File cacheDir = new File(app.getFilesDir(), "ytdlp-cache");
        //noinspection ResultOfMethodCallIgnored
        cacheDir.mkdirs();
        request.addOption("--cache-dir", cacheDir.getAbsolutePath());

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

        Function3<Float, Long, String, Unit> callback = (progress, eta, line) -> {
            tracker.onLine(line);
            return Unit.INSTANCE;
        };

        YoutubeDLResponse response = YoutubeDL.getInstance().execute(request, processId, true, callback);

        File output = pickOutput(tmp);
        if (output == null) {
            throw new IOException("No output file was created.\n" + tail(response.getOut()));
        }

        String ext = extension(output.getName());
        String mime = MediaSaver.mimeForExt(ext);
        boolean isAudio = audioOnly || MediaSaver.isAudioExt(ext);

        tracker.setPhase(ProgressTracker.PHASE_SAVING, null);
        listener.onStatus(app.getString(R.string.status_saving));
        return MediaSaver.save(app, output, output.getName(), mime, isAudio);
    }

    // ---------------------------------------------------------------- Spotify search

    /**
     * Search YouTube and pick the best matching result. Returns a watch URL, or null
     * when the search failed (the caller then falls back to ytsearch1).
     */
    private static String pickYouTube(Context app, String query, Spotify.Track track,
                                      String processId, Listener listener) throws YoutubeDL.CanceledException {
        try {
            YoutubeDLRequest req = new YoutubeDLRequest("ytsearch8:" + query);
            req.addOption("--flat-playlist");
            req.addOption("--no-warnings");
            req.addOption("--print", "%(id)s\t%(title)s\t%(channel)s\t%(duration)s\t%(view_count)s");
            addCacheDir(app, req);
            YoutubeDLResponse res = YoutubeDL.getInstance().execute(req, processId, false, null);
            String out = res.getOut() == null ? "" : res.getOut();
            String bestId = null;
            int bestScore = Integer.MIN_VALUE;
            for (String line : out.split("\\r?\\n")) {
                String[] p = line.split("\t", -1);
                if (p.length < 5) continue;
                String id = p[0].trim();
                if (id.isEmpty() || id.contains(" ") || "NA".equals(id)) continue;
                long dur = parseLongSafe(p[3]);
                long views = parseLongSafe(p[4]);
                if (dur > 0 && track.durationMs > 0) {
                    long sd = track.durationMs / 1000;
                    if (dur < 30 && sd > 60) continue;
                }
                int score = Spotify.scoreCandidate(track, p[1], p[2], dur, views);
                if (score > bestScore) {
                    bestScore = score;
                    bestId = id;
                }
            }
            if (bestId == null) return null;
            return "https://www.youtube.com/watch?v=" + bestId;
        } catch (YoutubeDL.CanceledException e) {
            throw e;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Search SoundCloud and pick the best matching result. Returns a page URL or null. */
    private static String pickSoundCloud(Context app, String query, Spotify.Track track,
                                         String processId) {
        try {
            YoutubeDLRequest req = new YoutubeDLRequest("scsearch5:" + query);
            req.addOption("--flat-playlist");
            req.addOption("--no-warnings");
            req.addOption("--print", "%(title)s\t%(uploader)s\t%(duration)s\t%(webpage_url)s");
            addCacheDir(app, req);
            YoutubeDLResponse res = YoutubeDL.getInstance().execute(req, processId, false, null);
            String out = res.getOut() == null ? "" : res.getOut();
            String bestUrl = null;
            int bestScore = Integer.MIN_VALUE;
            for (String line : out.split("\\r?\\n")) {
                String[] p = line.split("\t", -1);
                if (p.length < 4) continue;
                String pageUrl = p[3].trim();
                if (!pageUrl.startsWith("http")) continue;
                long dur = parseLongSafe(p[2]);
                int score = Spotify.scoreCandidate(track, p[0], p[1], dur, 0);
                if (score > bestScore) {
                    bestScore = score;
                    bestUrl = pageUrl;
                }
            }
            return bestUrl;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void addCacheDir(Context app, YoutubeDLRequest req) {
        File cacheDir = new File(app.getFilesDir(), "ytdlp-cache");
        //noinspection ResultOfMethodCallIgnored
        cacheDir.mkdirs();
        req.addOption("--cache-dir", cacheDir.getAbsolutePath());
    }

    private static long parseLongSafe(String s) {
        if (s == null) return 0;
        String t = s.trim();
        if (t.isEmpty() || "NA".equalsIgnoreCase(t) || "None".equalsIgnoreCase(t)) return 0;
        try {
            return Math.round(Double.parseDouble(t));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String messageOf(Throwable t) {
        if (t == null) return "";
        String m = t.getMessage();
        if (m == null || m.trim().isEmpty()) m = t.toString();
        return m;
    }

    // ---------------------------------------------------------------- errors

    private static String classifyError(Context app, String detail) {
        String d = detail.toLowerCase(Locale.US);
        if (d.contains("sign in to confirm") || d.contains("not a bot") || d.contains("confirm you")
                || d.contains("po_token") || d.contains("login required") && d.contains("youtube")) {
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

    // ---------------------------------------------------------------- output helpers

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
}

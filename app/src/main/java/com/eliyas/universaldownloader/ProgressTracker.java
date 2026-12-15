package com.eliyas.universaldownloader;

import android.os.SystemClock;

/**
 * Turns yt-dlp output lines into honest progress information.
 *
 * The library's own callback parses "[download] xx% ... ETA mm:ss" and keeps the last
 * value when a line does not match, so the bar jumps to 100% at the end of the first
 * stream and ffmpeg lines are reported as 99%. We ignore the library's numbers and use
 * raw lines instead:
 *
 *  - download progress comes from our own --progress-template lines
 *    ("UDLP|status|downloaded|total|estimate|speed"),
 *  - the video and audio streams are separate phases, each with its own percent and ETA,
 *  - ETA is calculated from the measured speed over the last few seconds,
 *  - merge / convert / finalize phases have no percent (the size is unknown there).
 */
public final class ProgressTracker {

    public static final int PHASE_PREPARING = 0;
    public static final int PHASE_SEARCH = 1;
    public static final int PHASE_DOWNLOAD_VIDEO = 2;
    public static final int PHASE_DOWNLOAD_AUDIO = 3;
    public static final int PHASE_DOWNLOAD = 4;
    public static final int PHASE_MERGE = 5;
    public static final int PHASE_CONVERT = 6;
    public static final int PHASE_FINALIZE = 7;
    public static final int PHASE_SAVING = 8;

    public static final class Update {
        public int phase;
        /** 0..1, or -1 when the phase has no measurable percent. */
        public float percent = -1f;
        /** seconds, -1 when unknown, 0 when this part is finished. */
        public long etaSeconds = -1;
        public long downloaded = -1;
        public long total = -1;
        /** bytes per second, -1 when unknown. */
        public double speed = -1;
        public String detail;
    }

    public interface Sink {
        void onUpdate(Update update);
    }

    private static final String PREFIX = "UDLP|";
    private static final double EMA_TAU_SECONDS = 2.0;

    private final boolean audioOnly;
    private final String audioFormat;
    private final Sink sink;

    private int phase = PHASE_PREPARING;
    private String detail;
    private int formatCount = 1;
    private int itemIndex = -1;
    private String lastDestination = "";
    private boolean finishedItem = false;

    private long itemStartMs = 0;
    private long lastSampleMs = 0;
    private long lastDownloadedBytes = -1;
    private boolean haveDelta = false;
    private double emaSpeed = -1;
    private long downloaded = -1;
    private long total = -1;
    private float percent = -1f;
    private long etaSeconds = -1;
    private long lastEmitMs = 0;

    public ProgressTracker(boolean audioOnly, String audioFormat, Sink sink) {
        this.audioOnly = audioOnly;
        this.audioFormat = audioFormat == null ? "" : audioFormat;
        this.sink = sink;
    }

    public int phase() {
        return phase;
    }

    /** Force a phase without percent (preparing, search, ...). */
    public void setPhase(int newPhase, String newDetail) {
        phase = newPhase;
        detail = newDetail;
        percent = -1f;
        etaSeconds = -1;
        downloaded = -1;
        total = -1;
        emaSpeed = -1;
        emit(true);
    }

    /** Start over for a new attempt (for example the SoundCloud fallback). */
    public void reset(int newPhase) {
        formatCount = 1;
        itemIndex = -1;
        lastDestination = "";
        finishedItem = false;
        resetItemStats();
        phase = newPhase;
        detail = null;
        percent = -1f;
        etaSeconds = -1;
        downloaded = -1;
        total = -1;
        emit(true);
    }

    private void resetItemStats() {
        itemStartMs = 0;
        lastSampleMs = 0;
        lastDownloadedBytes = -1;
        haveDelta = false;
        emaSpeed = -1;
        downloaded = -1;
        total = -1;
        percent = -1f;
        etaSeconds = -1;
    }

    private boolean isDownloadPhase() {
        return phase == PHASE_DOWNLOAD_VIDEO || phase == PHASE_DOWNLOAD_AUDIO || phase == PHASE_DOWNLOAD;
    }

    public void onLine(String rawLine) {
        if (rawLine == null) return;
        String line = rawLine.trim();
        if (line.isEmpty()) return;

        if (line.startsWith(PREFIX)) {
            onTemplate(line);
            return;
        }
        if (line.startsWith("[download] Destination:")) {
            onDestination(line);
            return;
        }
        int i = line.indexOf("Downloading ");
        if (i >= 0) {
            int j = line.indexOf(" format(s): ", i);
            if (j > i) {
                String count = line.substring(i + "Downloading ".length(), j).trim();
                try {
                    formatCount = Math.max(1, Integer.parseInt(count));
                } catch (NumberFormatException ignored) {
                }
                return;
            }
        }
        onMarker(line);
    }

    private void onMarker(String line) {
        int p;
        String d = null;
        if (line.startsWith("[Merger]") || line.startsWith("[VideoRemuxer]")
                || line.startsWith("[VideoConvertor]") || line.startsWith("[FixupM3u8]")
                || line.startsWith("[Muxer]")) {
            p = PHASE_MERGE;
        } else if (line.startsWith("[ExtractAudio]")) {
            p = PHASE_CONVERT;
            d = audioFormat;
        } else if (line.startsWith("[Metadata]") || line.startsWith("[EmbedThumbnail]")
                || line.startsWith("[EmbedSubtitle]") || line.startsWith("[ThumbnailsConvertor]")
                || line.startsWith("[SubtitlesConvertor]")) {
            p = PHASE_FINALIZE;
        } else {
            return;
        }
        if (p != phase || (d != null && !d.equals(detail))) {
            phase = p;
            detail = d;
            percent = -1f;
            etaSeconds = -1;
            emit(true);
        }
    }

    private void onDestination(String line) {
        if (!isDownloadPhase()) return;
        String path = line.substring(line.indexOf("Destination:") + "Destination:".length()).trim();
        if (path.equals(lastDestination) && !finishedItem) return;
        lastDestination = path;
        finishedItem = false;
        itemIndex++;
        phase = phaseForItem();
        detail = null;
        resetItemStats();
        itemStartMs = SystemClock.elapsedRealtime();
        emit(true);
    }

    private int phaseForItem() {
        if (audioOnly) return PHASE_DOWNLOAD_AUDIO;
        if (formatCount >= 2) return itemIndex == 0 ? PHASE_DOWNLOAD_VIDEO : PHASE_DOWNLOAD_AUDIO;
        return PHASE_DOWNLOAD_VIDEO;
    }

    private void onTemplate(String line) {
        String[] f = line.split("\\|", -1);
        if (f.length < 6) return;
        String status = f[1].trim();

        if (!isDownloadPhase()) {
            if (!"downloading".equals(status) && !"finished".equals(status)) return;
            // Some outputs start progress without a Destination line.
            finishedItem = false;
            itemIndex++;
            phase = phaseForItem();
            detail = null;
            resetItemStats();
            itemStartMs = SystemClock.elapsedRealtime();
        }

        long dl = parseLong(f[2]);
        long tot = parseLong(f[3]);
        if (tot <= 0) tot = parseLong(f[4]);
        double templateSpeed = parseDouble(f[5]);

        long now = SystemClock.elapsedRealtime();
        downloaded = dl;
        if (tot > 0) total = tot;

        if ("finished".equals(status)) {
            finishedItem = true;
            if (total > 0) downloaded = total;
            percent = 1f;
            etaSeconds = 0;
            emit(true);
            return;
        }

        if (downloaded >= 0 && lastDownloadedBytes >= 0 && downloaded < lastDownloadedBytes) {
            // The counter went back (new item or retry): start measuring again.
            haveDelta = false;
            emaSpeed = templateSpeed > 0 ? templateSpeed : -1;
        } else if (lastSampleMs > 0 && downloaded >= 0 && lastDownloadedBytes >= 0 && now > lastSampleMs) {
            double dt = (now - lastSampleMs) / 1000.0;
            double inst = (downloaded - lastDownloadedBytes) / dt;
            if (inst >= 0) {
                if (!haveDelta) {
                    // The first real measurement is better than yt-dlp's first speed guess.
                    emaSpeed = inst;
                    haveDelta = true;
                } else {
                    double alpha = 1.0 - Math.exp(-dt / EMA_TAU_SECONDS);
                    emaSpeed = alpha * inst + (1.0 - alpha) * emaSpeed;
                }
            }
        } else if (emaSpeed <= 0 && templateSpeed > 0) {
            emaSpeed = templateSpeed;
        }
        lastSampleMs = now;
        lastDownloadedBytes = downloaded;

        percent = -1f;
        etaSeconds = -1;
        if (total > 0 && downloaded >= 0) {
            float p = downloaded / (float) total;
            if (p < 0f) p = 0f;
            if (p > 1f) p = 1f;
            percent = p;
            long elapsed = now - itemStartMs;
            if (haveDelta && elapsed >= 1000 && emaSpeed > 1000 && downloaded >= 100 * 1024 && total > downloaded) {
                long eta = (long) Math.ceil((total - downloaded) / emaSpeed);
                if (eta >= 0 && eta <= 86400) etaSeconds = eta;
            }
        }
        emit(false);
    }

    private void emit(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastEmitMs < 120) return;
        lastEmitMs = now;
        Update u = new Update();
        u.phase = phase;
        u.detail = detail;
        if (isDownloadPhase()) {
            u.percent = percent;
            u.etaSeconds = etaSeconds;
            u.downloaded = downloaded;
            u.total = total;
            u.speed = emaSpeed > 0 ? emaSpeed : -1;
        }
        sink.onUpdate(u);
    }

    private static long parseLong(String s) {
        if (s == null) return -1;
        String t = s.trim();
        if (t.isEmpty() || "NA".equalsIgnoreCase(t) || "None".equalsIgnoreCase(t)) return -1;
        try {
            return (long) Double.parseDouble(t);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static double parseDouble(String s) {
        if (s == null) return -1;
        String t = s.trim();
        if (t.isEmpty() || "NA".equalsIgnoreCase(t) || "None".equalsIgnoreCase(t)) return -1;
        try {
            return Double.parseDouble(t);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}

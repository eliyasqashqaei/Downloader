package com.app.universaldownloader;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Environment;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Universal media downloader.
 * Platform order:
 *   YouTube       -> Cobalt instances / Invidious fallback
 *   TikTok        -> Cobalt instances / tikwm
 *   Instagram     -> Cobalt instances / instagram oEmbed scrape
 *   Telegram      -> public channel scrape (t.me/s/...)
 *   SoundCloud    -> Cobalt instances
 *   Spotify       -> embed page preview (30s MP3, official limitation)
 *   Generic       -> direct file probe / cobalt
 */
public class MainActivity extends Activity {

    private EditText etUrl;
    private Button btnDownload, btnHistory;
    private TextView tvStatus, tvLog;
    private ProgressBar pb;

    private DownloadManager dm;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private long lastDownloadId = -1;

    // Working Cobalt instances (no API key) discovered & live-tested at build time.
    private static final String[] COBALT_HOSTS = {
            "https://cobaltapi.cjs.nz",
            "https://rue-cobalt.xenon.zone",
    };

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);

        etUrl = (EditText) findViewById(R.id.etUrl);
        btnDownload = (Button) findViewById(R.id.btnDownload);
        btnHistory = (Button) findViewById(R.id.btnHistory);
        tvStatus = (TextView) findViewById(R.id.tvStatus);
        tvLog = (TextView) findViewById(R.id.tvLog);
        pb = (ProgressBar) findViewById(R.id.pb);

        dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
        registerReceiver(onComplete, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE));

        btnDownload.setOnClickListener(v -> {
            String url = etUrl.getText().toString().trim();
            if (url.isEmpty()) {
                log("لطفاً لینک وارد کنید");
                return;
            }
            int platform = detectPlatform(url);
            log("پلتفرم تشخیص داده شد: " + platformName(platform));
            new ResolveTask().execute(Integer.toString(platform), url);
        });

        btnHistory.setOnClickListener(v -> {
            String h = readHistory();
            tvLog.setText(h.isEmpty() ? "تاریخچه‌ای وجود ندارد." : h);
        });

        log(getString(R.string.status_idle));
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        try { unregisterReceiver(onComplete); } catch (Exception ignored) {}
    }

    /* ---------- platform detection ---------- */
    private static int detectPlatform(String url) {
        String l = url.toLowerCase();
        if (l.contains("youtube.com") || l.contains("youtu.be") || l.contains("youtube-nocookie.com")) return 1;
        if (l.contains("tiktok.com") || l.contains("vm.tiktok.com")) return 2;
        if (l.contains("instagram.com") || l.contains("instagr.am")) return 3;
        if (l.contains("t.me") || l.contains("telegram.org")) return 4;
        if (l.contains("soundcloud.com") || l.contains("snd.sc")) return 5;
        if (l.contains("open.spotify.com") || l.contains("spotify.link")) return 6;
        return 7;
    }

    private static String platformName(int p) {
        switch (p) {
            case 1: return "یوتیوب";
            case 2: return "تیک تاک";
            case 3: return "اینستاگرام";
            case 4: return "تلگرام";
            case 5: return "ساندکلاود";
            case 6: return "اسپاتیفای (پیش‌نمایش)";
            default: return "سایر سایت‌ها";
        }
    }

    /* ---------- resolve (async) ---------- */
    private class ResolveTask extends AsyncTask<String, Void, String> {
        private int platform;
    @Override
        protected void onPreExecute() {
            setBusy(true);
            tvStatus.setText(getString(R.string.msg_detecting));
        }
        @Override
        protected String doInBackground(String[] args) {
            platform = Integer.parseInt(args[0]);
            String url = args[1];
            try {
                switch (platform) {
                    case 1: return resolveYouTube(url);
                    case 2: return resolveTikTok(url);
                    case 3: return resolveInstagram(url);
                    case 4: return resolveTelegram(url);
                    case 5: return resolveSoundCloud(url);
                    case 6: return resolveSpotify(url);
                    default: return resolveGeneric(url);
                }
            } catch (Exception e) {
                return "ERR:" + e.getMessage();
            }
        }
        @Override
        protected void onPostExecute(String result) {
            setBusy(false);
            if (result.startsWith("ERR:")) {
                tvStatus.setText(getString(R.string.msg_fail).replace("{e}", result.substring(4)));
                log("خطا: " + result.substring(4));
                return;
            }
            // result format:  directUrl|title|mime
            String[] parts = result.split("\\|", 3);
            String direct = parts[0];
            String title = parts.length > 1 ? parts[1] : "media";
            String mime = parts.length > 2 ? parts[2] : "application/octet-stream";
            log("لینک مستقیم پیدا شد: " + (direct.length() > 120 ? direct.substring(0, 120) + "…" : direct));
            if (platform == 6) {
                tvStatus.setText(getString(R.string.msg_spotify_limit));
                log(getString(R.string.msg_spotify_limit));
            }
            startDownload(direct, title, mime);
        }
    }

    /* ---------- resolvers ---------- */
    private String resolveYouTube(String url) throws Exception {
        // Try Cobalt instances first (video mp4 720)
        for (String host : COBALT_HOSTS) {
            try {
                String r = cobalt(host, url, "video", "mp4", "720");
                if (r != null) return r;
            } catch (Exception ignored) {}
        }
        // Fallback: Invidious audio mp4 (itag 140) direct googlevideo URL
        String inv = "https://yt.chocolatemoo53.com/api/v1/videos/" + videoId(url);
        String body = get(inv);
        String title = jsonStr(body, "title");
        if (title == null) title = "youtube";
        int pos = body.indexOf("\"type\":\"audio/mp4");
        if (pos >= 0) {
            String seg = body.substring(pos);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"url\":\"([^\"]+)\"").matcher(seg);
            if (m.find()) {
                String u = m.group(1).replace("\\/", "/");
                if (!TextUtils.isEmpty(u)) return u + "|" + title + "|audio/mp4";
            }
        }
        throw new Exception("no stream found");
    }

    private static String videoId(String url) {
        if (url.contains("youtu.be/")) return url.substring(url.lastIndexOf("/") + 1).split("[?&]")[0];
        if (url.contains("v=")) return url.split("[?&]v=")[1].split("&")[0];
        return url;
    }

    private String resolveTikTok(String url) throws Exception {
        for (String host : COBALT_HOSTS) {
            try {
                String r = cobalt(host, url, "video", "mp4", "720");
                if (r != null) return r;
            } catch (Exception ignored) {}
        }
        // tikwm fallback
        String api = "https://www.tikwm.com/api/?url=" + URLEncoder.encode(url, StandardCharsets.UTF_8);
        String body = get(api);
        String play = jsonStr(body, "play");
        String title = jsonStr(body, "title");
        if (title == null) title = "tiktok";
        if (!TextUtils.isEmpty(play)) return play + "|" + title + "|video/mp4";
        String music = jsonStr(body, "music");
        if (!TextUtils.isEmpty(music)) return music + "|" + title + "|audio/mp3";
        throw new Exception("no tiktok media found");
    }

    private String resolveInstagram(String url) throws Exception {
        for (String host : COBALT_HOSTS) {
            try {
                String r = cobalt(host, url, "video", "mp4", "720");
                if (r != null) return r;
            } catch (Exception ignored) {}
        }
        // oEmbed scrape as lightweight fallback (returns image; video needs login on public page)
        String oembed = "https://api.instagram.com/oembed?url=" + URLEncoder.encode(url, StandardCharsets.UTF_8);
        try {
            String body = get(oembed);
            String title = jsonStr(body, "title");
            if (title == null) title = "instagram";
            String thumb = jsonStr(body, "thumbnail_url");
            if (!thumb.isEmpty()) return thumb + "|" + title + "|image/jpeg";
        } catch (Exception ignored) {}
        throw new Exception("instagram media not publicly available (try cobalt instance)");
    }

    private String resolveTelegram(String url) throws Exception {
        String body = get(url);
        // find video src in t.me/s page
        String video = extractAttr(body, "<video", "src");
        if (video == null) video = extractAttr(body, "og:video", "content");
        if (video != null) {
            if (!video.startsWith("http")) video = "https://t.me" + video;
            return video + "|telegram|video/mp4";
        }
        String img = extractAttr(body, "<img", "src");
        if (img != null) {
            if (!img.startsWith("http")) img = "https://t.me" + img;
            return img + "|telegram|image/jpeg";
        }
        throw new Exception("no media in telegram link");
    }

    private String resolveSoundCloud(String url) throws Exception {
        for (String host : COBALT_HOSTS) {
            try {
                String r = cobalt(host, url, "audio", "mp3", "best");
                if (r != null) return r;
            } catch (Exception ignored) {}
        }
        throw new Exception("soundcloud media not found");
    }

    private String resolveSpotify(String url) throws Exception {
        String html = get(url);
        // embed page contains p.scdn.co mp3-preview (30 seconds)
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("https?://[^\"']*p\\.scdn\\.co/mp3-preview/[^\"']+").matcher(html);
        if (m.find()) {
            String preview = m.group(0);
            return preview + "|spotify-preview|audio/mp3";
        }
        // fallback: metadata title only
        m = java.util.regex.Pattern.compile("<meta property=\"og:title\" content=\"([^\"]+)\"").matcher(html);
        String title = m.find() ? m.group(1) : "spotify";
        throw new Exception("no 30s preview available for: " + title);
    }

    private String resolveGeneric(String url) throws Exception {
        HttpURLConnection c = null;
        try {
            URL u = new URL(url);
            c = (HttpURLConnection) u.openConnection();
            c.setInstanceFollowRedirects(true);
            c.setRequestMethod("HEAD");
            c.setConnectTimeout(12000);
            c.setReadTimeout(12000);
            c.connect();
            int code = c.getResponseCode();
            String ct = c.getContentType();
            String loc = c.getHeaderField("Location");
            String finalUrl = (loc != null) ? loc : url;
            if (code >= 400) throw new Exception("server returned " + code);
            String name = guessName(url, ct);
            return finalUrl + "|" + name + "|" + (ct == null ? "application/octet-stream" : ct);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private String cobalt(String host, String url, String mode, String format, String quality) throws Exception {
        String body = "{\"url\":\"" + url + "\",\"downloadMode\":\"" + mode + "\",\"videoQuality\":\"" + quality + "\",\"audioFormat\":\"" + format + "\",\"filenamePattern\":\"classic\"}";
        String resp = postJson(host + "/", body);
        String status = jsonStr(resp, "status");
        String direct = jsonStr(resp, "url");
        if ("tunnel".equals(status) && !TextUtils.isEmpty(direct)) {
            String title = jsonStr(resp, "title");
            if (title == null) title = "media";
            return direct + "|" + title + "|video/mp4";
        }
        if ("redirect".equals(status) && !TextUtils.isEmpty(direct)) {
            String title = jsonStr(resp, "title");
            if (title == null) title = "media";
            return direct + "|" + title + "|video/mp4";
        }
        if ("picker".equals(status) && !TextUtils.isEmpty(direct)) {
            String title = jsonStr(resp, "title");
            if (title == null) title = "media";
            return direct + "|" + title + "|video/mp4";
        }
        return null;
    }

    private static String jsonStr(String json, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    /* ---------- download ---------- */
    private void startDownload(String directUrl, String title, String mime) {
        Uri uri = Uri.parse(directUrl);
        DownloadManager.Request req = new DownloadManager.Request(uri);
        req.setTitle(safeFileName(title));
        req.setDescription("دانلود شده توسط دانلودر جهانی");
        req.setMimeType(mime);
        req.allowScanningByMediaScanner();
        req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        File dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "UniversalDownloader");
        dir.mkdirs();
        File out = new File(dir, safeFileName(title) + "." + ext(mime));
        req.setDestinationUri(Uri.fromFile(out));
        lastDownloadId = dm.enqueue(req);
        tvStatus.setText(getString(R.string.msg_downloading).replace("{p}", "0"));
        log("شروع دانلود: " + out.getAbsolutePath());
        appendHistory(title, directUrl, out.getAbsolutePath());
    }

    private final BroadcastReceiver onComplete = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
            if (id == lastDownloadId) {
                tvStatus.setText(getString(R.string.msg_done) + " " + lastFileName());
                pb.setProgress(100);
                log("دانلود تمام شد.");
            }
        }
    };

    private String lastFileName() {
        return "";
    }

    /* ---------- helpers ---------- */
    private String get(String u) throws Exception {
        HttpURLConnection c = null;
        try {
            URL url = new URL(u);
            c = (HttpURLConnection) url.openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(18000);
            c.setReadTimeout(25000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12)");
            try (InputStream in = c.getInputStream();
                 BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
                return sb.toString();
            }
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private String postJson(String u, String json) throws Exception {
        HttpURLConnection c = null;
        try {
            URL url = new URL(u);
            c = (HttpURLConnection) url.openConnection();
            c.setInstanceFollowRedirects(true);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(35000);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12)");
            byte[] b = json.getBytes(StandardCharsets.UTF_8);
            c.getOutputStream().write(b);
            c.getOutputStream().flush();
            int code = c.getResponseCode();
            if (code >= 400) throw new Exception("HTTP " + code);
            try (InputStream in = c.getInputStream();
                 BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
                return sb.toString();
            }
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String extractAttr(String html, String tag, String attr) {
        String pat = tag + "\\b[^>]*\\b" + attr + "\\s*=\\s*\"([^\"]*)\"";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(pat, java.util.regex.Pattern.CASE_INSENSITIVE).matcher(html);
        return m.find() ? m.group(1) : null;
    }

    private static String guessName(String url, String ct) {
        try {
            String path = new URL(url).getPath();
            String name = path.substring(path.lastIndexOf("/") + 1);
            if (name.isEmpty() || name.contains("?")) name = "media";
            String base = name.contains(".") ? name.substring(0, name.lastIndexOf(".")) : name;
            if (ct != null && ct.contains("audio")) return base + ".mp3";
            if (ct != null && ct.contains("video")) return base + ".mp4";
            return base;
        } catch (Exception e) {
            return "media";
        }
    }

    private static String ext(String mime) {
        if (mime == null) return "bin";
        if (mime.contains("mp4") || mime.contains("video")) return "mp4";
        if (mime.contains("mp3") || mime.contains("audio")) return "mp3";
        if (mime.contains("jpeg") || mime.contains("jpg")) return "jpg";
        if (mime.contains("png")) return "png";
        return "bin";
    }

    private static String safeFileName(String s) {
        String n = s.replaceAll("[^a-zA-Z0-9._-آ-ی ]", "_").trim();
        if (n.isEmpty()) n = "media";
        if (n.length() > 80) n = n.substring(0, 80);
        return n;
    }

    private void setBusy(boolean b) {
        btnDownload.setEnabled(!b);
        pb.setVisibility(b ? View.VISIBLE : View.GONE);
        if (!b) pb.setProgress(0);
    }

    private void log(String msg) {
        tvLog.append(msg + "\n");
    }

    /* ---------- tiny history (internal storage) ---------- */
    private void appendHistory(String title, String url, String path) {
        String entry = java.text.SimpleDateFormat.getDateTimeInstance().format(new java.util.Date())
                + " | " + title + "\n  " + url + "\n  " + path + "\n\n";
        android.content.SharedPreferences sp = getPreferences(MODE_PRIVATE);
        String old = sp.getString("history", "");
        sp.edit().putString("history", entry + old).apply();
    }

    private String readHistory() {
        return getPreferences(MODE_PRIVATE).getString("history", "");
    }
}

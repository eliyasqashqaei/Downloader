package com.eliyas.universaldownloader;

import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Spotify support.
 *
 * Spotify files are DRM protected, so nothing can be downloaded from Spotify itself
 * without an account and without breaking the rules. The app reads the public track
 * information (title, artists, duration) from the Spotify embed page for a track,
 * album or playlist link, and later downloads the same song from YouTube (or
 * SoundCloud as a fallback). The candidate results are scored so the closest match
 * wins.
 */
public final class Spotify {

    public static final int KIND_TRACK = 1;
    public static final int KIND_ALBUM = 2;
    public static final int KIND_PLAYLIST = 3;

    private static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";
    private static final Pattern OPEN_SPOTIFY_LINK = Pattern.compile(
            "https://open\\.spotify\\.com/(?:intl-[a-z]{2}(?:-[a-z]{2})?/)?(track|album|playlist)/[A-Za-z0-9]+");

    public static final class Link {
        /** 0 = a Spotify link that is not a track, album or playlist. */
        public int kind;
        public String id = "";
    }

    public static final class Track {
        public String title = "";
        public String artists = "";
        public long durationMs = 0;
        /** Album or playlist name when the link was an album or playlist. */
        public String listName = "";
        public int listKind = 0;

        public String query() {
            String a = artists == null ? "" : artists.trim();
            String t = title == null ? "" : title.trim();
            return a.isEmpty() ? t : t + " " + a;
        }
    }

    private Spotify() {
    }

    /** True when the text looks like any Spotify link. No network access. */
    public static boolean looksLikeSpotify(String url) {
        if (url == null) return false;
        String s = url.trim();
        if (s.toLowerCase(Locale.US).startsWith("spotify:")) return true;
        try {
            String host = Uri.parse(s).getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.US);
            return host.equals("open.spotify.com") || host.endsWith(".spotify.com")
                    || host.equals("spotify.link") || host.equals("spoti.fi")
                    || host.endsWith(".spoti.fi") || host.endsWith(".spotify.link");
        } catch (Exception e) {
            return false;
        }
    }

    /** Parse a Spotify link. Returns null when it is not a Spotify link. */
    public static Link parseLink(String url) {
        if (url == null) return null;
        String s = url.trim();
        if (s.toLowerCase(Locale.US).startsWith("spotify:")) {
            String[] parts = s.split(":");
            if (parts.length < 3) return null;
            Link l = new Link();
            l.kind = kindFromName(parts[1]);
            l.id = cleanId(parts[2]);
            return l;
        }
        Uri uri;
        try {
            uri = Uri.parse(s);
        } catch (Exception e) {
            return null;
        }
        String host = uri.getHost();
        if (host == null) return null;
        host = host.toLowerCase(Locale.US);
        boolean spotifyHost = host.equals("open.spotify.com") || host.endsWith(".spotify.com")
                || host.equals("spotify.link") || host.equals("spoti.fi") || host.endsWith(".spoti.fi")
                || host.endsWith(".spotify.link");
        if (!spotifyHost) return null;

        List<String> seg = uri.getPathSegments();
        if (seg != null) {
            for (int i = 0; i < seg.size() - 1; i++) {
                int kind = kindFromName(seg.get(i));
                if (kind == 1 || kind == 2 || kind == 3) {
                    String id = cleanId(seg.get(i + 1));
                    if (id.isEmpty()) continue;
                    Link l = new Link();
                    l.kind = kind;
                    l.id = id;
                    return l;
                }
            }
        }
        Link l = new Link();
        l.kind = 0;
        return l;
    }

    /**
     * Follow a short Spotify link (spotify.link, spoti.fi) to the real open.spotify.com URL.
     * Returns the original string when it is not a short link or cannot be expanded.
     */
    public static String expandShortLink(String url) {
        if (url == null) return null;
        String current = url.trim();
        try {
            for (int i = 0; i < 5; i++) {
                String host = Uri.parse(current).getHost();
                if (host == null) return current;
                host = host.toLowerCase(Locale.US);
                boolean shortHost = host.equals("spotify.link") || host.endsWith(".spotify.link")
                        || host.equals("spoti.fi") || host.endsWith(".spoti.fi");
                if (!shortHost) return current;

                HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("User-Agent", USER_AGENT);
                String loc = null;
                String body = null;
                try {
                    int code = conn.getResponseCode();
                    if (code >= 300 && code < 400) {
                        loc = conn.getHeaderField("Location");
                    } else if (code >= 200 && code < 300) {
                        body = readAll(conn.getInputStream(), 256 * 1024);
                    }
                } finally {
                    conn.disconnect();
                }
                if (loc != null) {
                    if (loc.startsWith("/")) loc = "https://" + host + loc;
                    current = loc;
                    continue;
                }
                if (body != null) {
                    Matcher m = OPEN_SPOTIFY_LINK.matcher(body);
                    if (m.find()) return m.group();
                }
                return current;
            }
            return current;
        } catch (Exception e) {
            return url;
        }
    }

    /**
     * Read the song information from the public Spotify embed page.
     * For albums and playlists the first playable track is used.
     */
    public static Track fetch(Context app, Link link) throws IOException {
        String kindName = link.kind == KIND_ALBUM ? "album" : link.kind == KIND_PLAYLIST ? "playlist" : "track";
        try {
            String html = httpGet("https://open.spotify.com/embed/" + kindName + "/" + link.id
                    + "?utm_source=generator&theme=0");
            Track t = parseEmbed(html, link.kind);
            if (t != null) return t;
        } catch (Exception ignored) {
        }
        if (link.kind == KIND_TRACK) {
            try {
                String json = httpGet("https://open.spotify.com/oembed?url="
                        + URLEncoder.encode("https://open.spotify.com/track/" + link.id, "UTF-8"));
                JSONObject o = new JSONObject(json);
                String title = clean(o.optString("title", ""));
                if (!title.isEmpty()) {
                    Track t = new Track();
                    t.title = title;
                    return t;
                }
            } catch (Exception ignored) {
            }
        }
        throw new IOException("Spotify metadata not available");
    }

    private static Track parseEmbed(String html, int linkKind) {
        try {
            JSONObject entity = entityFromHtml(html);
            if (entity == null) return null;
            if (linkKind == KIND_TRACK) {
                String title = clean(firstNonEmpty(entity.optString("name", ""), entity.optString("title", "")));
                if (title.isEmpty()) return null;
                Track t = new Track();
                t.title = title;
                t.artists = clean(artistsOfTrackEntity(entity));
                t.durationMs = entity.optLong("duration", 0);
                return t;
            }
            JSONArray list = entity.optJSONArray("trackList");
            if (list == null) return null;
            String listName = clean(firstNonEmpty(entity.optString("name", ""), entity.optString("title", "")));
            for (int i = 0; i < list.length(); i++) {
                JSONObject e = list.optJSONObject(i);
                if (e == null) continue;
                String uri = e.optString("uri", "");
                if (uri.contains(":local:")) continue;
                String title = clean(e.optString("title", ""));
                if (title.isEmpty()) continue;
                Track t = new Track();
                t.title = title;
                t.artists = clean(e.optString("subtitle", ""));
                t.durationMs = e.optLong("duration", 0);
                t.listKind = linkKind;
                t.listName = listName;
                return t;
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String artistsOfTrackEntity(JSONObject entity) {
        JSONArray arr = entity.optJSONArray("artists");
        if (arr != null && arr.length() > 0) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject a = arr.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "").trim();
                if (name.isEmpty()) continue;
                if (sb.length() > 0) sb.append(", ");
                sb.append(name);
            }
            if (sb.length() > 0) return sb.toString();
        }
        return entity.optString("subtitle", "");
    }

    private static JSONObject entityFromHtml(String html) {
        String marker = "<script id=\"__NEXT_DATA__\" type=\"application/json\">";
        int start = html.indexOf(marker);
        if (start < 0) return null;
        start += marker.length();
        int end = html.indexOf("</script>", start);
        if (end <= start) return null;
        try {
            JSONObject root = new JSONObject(html.substring(start, end));
            JSONObject props = root.optJSONObject("props");
            if (props == null) return null;
            JSONObject pageProps = props.optJSONObject("pageProps");
            if (pageProps == null) return null;
            JSONObject state = pageProps.optJSONObject("state");
            if (state == null) return null;
            JSONObject data = state.optJSONObject("data");
            if (data == null) return null;
            return data.optJSONObject("entity");
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- match scoring

    private static final String[] BAD_WORDS = {
            "karaoke", "cover", "remix", "reaction", "parody", "sped up", "slowed", "nightcore",
            "instrumental", "8d", "bass boosted", "pitched", "chipmunk", "mashup", "tribute", "loop",
            "1 hour", "10 hours", "concert", "acoustic", "demo", "ai", "live"
    };
    private static final int[] BAD_PENALTY = {
            -40, -30, -15, -40, -30, -30, -25, -35,
            -25, -30, -25, -30, -30, -20, -15, -20,
            -20, -20, -10, -10, -10, -12, -12
    };

    /**
     * Score one search result against the Spotify track. Higher is better.
     * The score rewards matching title words, the main artist in the title or channel,
     * an official "- Topic" channel and a similar duration, and punishes covers,
     * remixes, sped up versions and similar different recordings.
     */
    public static int scoreCandidate(Track t, String candTitle, String candChannel, long candDurationSec, long viewCount) {
        String st = norm(t.title);
        String ct = norm(candTitle);
        String cc = norm(candChannel);
        List<String> titleTokens = words(st);
        if (titleTokens.isEmpty()) return -100;

        int hit = 0;
        for (String w : titleTokens) {
            if (containsWord(ct, w)) hit++;
        }
        int score = Math.round(45f * hit / titleTokens.size());

        String primary = norm(primaryArtist(t.artists));
        List<String> pTokens = words(primary);
        if (!pTokens.isEmpty()) {
            int inTitle = 0, inChannel = 0;
            for (String w : pTokens) {
                if (containsWord(ct, w)) inTitle++;
                if (containsWord(cc, w)) inChannel++;
            }
            score += Math.round(20f * inTitle / pTokens.size());
            score += Math.round(20f * inChannel / pTokens.size());
            if (inChannel == pTokens.size()) score += 8;
        }
        if (cc.endsWith(" topic")) score += 25;

        if (t.durationMs > 0 && candDurationSec > 0) {
            long sd = Math.round(t.durationMs / 1000.0);
            long diff = Math.abs(sd - candDurationSec);
            if (diff <= 2) score += 20;
            else if (diff <= 5) score += 10;
            else if (diff <= 12) score += 2;
            else if (diff > Math.max(25, sd / 4)) score -= 25;
        }

        for (int i = 0; i < BAD_WORDS.length; i++) {
            String bad = BAD_WORDS[i];
            boolean multi = bad.indexOf(' ') >= 0;
            boolean inCand = multi ? ct.contains(bad) : containsWord(ct, bad);
            if (!inCand) continue;
            boolean inOrig = multi ? st.contains(bad) : containsWord(st, bad);
            if (!inOrig) score += BAD_PENALTY[i];
        }
        if (containsWord(ct, "audio") && !containsWord(st, "audio")) score += 6;
        if (viewCount > 0) score += (int) Math.min(6, Math.log10(viewCount + 1));
        return score;
    }

    /** "Artist A, Artist B feat. C" -> "Artist A". */
    public static String primaryArtist(String artists) {
        if (artists == null) return "";
        String[] parts = artists.split("(?i)\\s*(?:,|&|/|\\bfeat\\.?\\b|\\bft\\.?\\b|\\band\\b|\\bx\\b)\\s*");
        for (String p : parts) {
            if (p != null && !p.trim().isEmpty()) return p.trim();
        }
        return artists.trim();
    }

    private static String norm(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFKD);
        n = n.replaceAll("\\p{M}+", "");
        n = n.toLowerCase(Locale.ROOT).replace('\u00a0', ' ');
        n = n.replaceAll("[^a-z0-9\\u0600-\\u06FF]+", " ").trim();
        return n.replaceAll("\\s+", " ");
    }

    private static List<String> words(String normalized) {
        List<String> list = new ArrayList<>();
        if (normalized.isEmpty()) return list;
        for (String w : normalized.split(" ")) {
            if (w.length() >= 2) list.add(w);
        }
        return list;
    }

    private static boolean containsWord(String normalizedText, String word) {
        if (word.isEmpty()) return false;
        return (" " + normalizedText + " ").contains(" " + word + " ");
    }

    private static String clean(String s) {
        if (s == null) return "";
        String t = s.replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
        return "null".equals(t) ? "" : t;
    }

    private static String firstNonEmpty(String a, String b) {
        return (a != null && !a.trim().isEmpty()) ? a : (b == null ? "" : b);
    }

    private static int kindFromName(String raw) {
        if (raw == null) return 0;
        String s = raw.trim().toLowerCase(Locale.US);
        if ("track".equals(s)) return KIND_TRACK;
        if ("album".equals(s)) return KIND_ALBUM;
        if ("playlist".equals(s)) return KIND_PLAYLIST;
        return 0;
    }

    private static String cleanId(String raw) {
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

    private static String httpGet(String urlString) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlString).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(12000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        try {
            int code = conn.getResponseCode();
            if (code >= 400) throw new IOException("HTTP " + code);
            try (InputStream in = conn.getInputStream()) {
                return readAll(in, 4 * 1024 * 1024);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream stream, int maxChars) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            char[] buf = new char[8192];
            int n;
            while ((n = reader.read(buf)) > 0) {
                sb.append(buf, 0, n);
                if (sb.length() > maxChars) break;
            }
        }
        return sb.toString();
    }
}

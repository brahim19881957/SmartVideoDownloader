package dz.smartvideo.downloader;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * FAST native analysis (no Python process): oEmbed metadata + YouTube InnerTube.
 * Measured from build VM: YouTube oEmbed ~0.45s, InnerTube ANDROID_VR ~0.49s with
 * direct (unciphered) format URLs. yt-dlp remains fallback + playlist listing.
 * Result JSON mirrors yt-dlp shape: title/duration/thumbnail/formats[] where each
 * format has height/width/vcodec/acodec/ext/url/filesize.
 */
public final class Fast {
    /** UA of the InnerTube client that issued the stream URLs; googlevideo 403s mismatched UAs. */
    public static final String STREAM_UA =
            "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L) gzip";
    private static final Map<String, JSONObject> CACHE =
            java.util.Collections.synchronizedMap(new LinkedHashMap<String, JSONObject>(16, 0.75f, true) {
                protected boolean removeEldestEntry(Map.Entry<String, JSONObject> e) { return size() > 50; }
            });
    public static JSONObject cached(String url) { return CACHE.get(Engine.normalizeUrl(url)); }
    private static final Map<String, Long> CACHE_TS =
            java.util.Collections.synchronizedMap(new java.util.HashMap<String, Long>());
    public static void putCache(String url, JSONObject j) {
        CACHE.put(Engine.normalizeUrl(url), j);
        CACHE_TS.put(Engine.normalizeUrl(url), System.currentTimeMillis());
        saveDisk();
    }
    // ---- persistent analysis cache: metadata 6h, format URLs only 30min ----
    private static android.content.Context appCtx;
    public static void initDisk(android.content.Context c) {
        appCtx = c.getApplicationContext();
        new Thread(new Runnable() { public void run() { loadDisk(); } }).start();
    }
    private static java.io.File diskFile() {
        return new java.io.File(appCtx.getCacheDir(), "analysis-cache.json");
    }
    private static synchronized void loadDisk() {
        try {
            java.io.File f = diskFile();
            if (!f.exists()) return;
            byte[] b = new byte[(int) Math.min(f.length(), 4_000_000)];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(b); in.close();
            JSONObject all = new JSONObject(new String(b, 0, n, "UTF-8"));
            long now = System.currentTimeMillis();
            java.util.Iterator<String> it = all.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject e = all.optJSONObject(k);
                if (e == null) continue;
                long age = now - e.optLong("ts");
                if (age > 6L * 3600 * 1000) continue; // metadata TTL 6h
                JSONObject info = e.optJSONObject("info");
                if (info == null) continue;
                if (age > 30L * 60 * 1000) { // stream URLs stale: keep qualities, drop URLs
                    JSONArray fm = info.optJSONArray("formats");
                    if (fm != null) for (int i = 0; i < fm.length(); i++) {
                        JSONObject fo = fm.optJSONObject(i);
                        if (fo != null) { fo.remove("url"); fo.put("_direct", false); }
                    }
                }
                CACHE.put(k, info);
                CACHE_TS.put(k, e.optLong("ts"));
            }
        } catch (Throwable ignored) { }
    }
    private static synchronized void saveDisk() {
        if (appCtx == null) return;
        new Thread(new Runnable() { public void run() {
            try {
                JSONObject all = new JSONObject();
                synchronized (CACHE) {
                    int count = 0;
                    for (Map.Entry<String, JSONObject> e : CACHE.entrySet()) {
                        if (++count > 50) break;
                        JSONObject w = new JSONObject();
                        Long ts = CACHE_TS.get(e.getKey());
                        w.put("ts", ts != null ? ts : System.currentTimeMillis());
                        w.put("info", e.getValue());
                        all.put(e.getKey(), w);
                    }
                }
                java.io.FileOutputStream o = new java.io.FileOutputStream(diskFile());
                o.write(all.toString().getBytes("UTF-8")); o.close();
            } catch (Throwable ignored) { }
        } }).start();
    }

    private static String http(String method, String url, String body, String ua) throws Exception {
        try { return httpOnce(method, url, body, ua, 0); }
        catch (java.io.IOException e) { return httpOnce(method, url, body, ua, 0); } // one fast retry
    }
    private static String httpOnce(String method, String url, String body, String ua, int cap) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(4000); c.setReadTimeout(6000);
        c.setRequestProperty("User-Agent", ua != null ? ua
                : "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        c.setRequestProperty("Accept-Encoding", "gzip");
        c.setRequestProperty("Connection", "keep-alive");
        if (body != null) {
            c.setRequestMethod("POST"); c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            OutputStream o = c.getOutputStream(); o.write(body.getBytes("UTF-8")); o.close();
        }
        int code = c.getResponseCode();
        InputStream in = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
        if (in == null) throw new Exception("HTTP " + code);
        if ("gzip".equalsIgnoreCase(c.getContentEncoding()))
            in = new java.util.zip.GZIPInputStream(in);
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder(); char[] buf = new char[8192]; int n;
        while ((n = r.read(buf)) > 0) {
            sb.append(buf, 0, n);
            if (cap > 0 && sb.length() > cap) break;
        }
        r.close();
        if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
        return sb.toString();
    }
    /** OpenGraph scrape (og:title/og:image) with mobile UA — races oEmbed for FB/IG. */
    public static JSONObject ogMeta(String url) {
        try {
            String html = httpOnce("GET", Engine.normalizeUrl(url), null,
                    "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 "
                    + "(KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1", 262144);
            JSONObject out = new JSONObject();
            out.put("title", og(html, "og:title"));
            out.put("thumbnail", og(html, "og:image").replace("&amp;", "&"));
            out.put("duration", 0);
            out.put("_fast_meta", true);
            return out.optString("title").isEmpty() ? null : out;
        } catch (Throwable e) { return null; }
    }
    private static String og(String html, String prop) {
        String q = "[" + (char)34 + (char)39 + "]";
        Matcher m = Pattern.compile("<meta[^>]+(?:property|name)=" + q + prop
                + q + "[^>]+content=" + q + "([^" + (char)34 + (char)39 + "]*)",
                Pattern.CASE_INSENSITIVE).matcher(html);
        if (m.find()) return m.group(1);
        m = Pattern.compile("<meta[^>]+content=" + q + "([^" + (char)34 + (char)39 + "]*)" + q
                + "[^>]+(?:property|name)=" + q + prop + q,
                Pattern.CASE_INSENSITIVE).matcher(html);
        return m.find() ? m.group(1) : "";
    }
    private static JSONObject getJson(String url) throws Exception {
        return new JSONObject(http("GET", url, null, null));
    }

    public static String youtubeId(String url) {
        Matcher m = Pattern.compile("(?:youtube\\.com/(?:watch\\?[^#]*v=|shorts/|live/|embed/|v/)|youtu\\.be/)([A-Za-z0-9_-]{11})")
                .matcher(url);
        return m.find() ? m.group(1) : null;
    }
    public static boolean isPlaylist(String url) {
        return url.contains("list=") || url.contains("/playlist") || url.contains("/channel/")
                || url.contains("/@") && !url.contains("/watch") && youtubeId(url) == null;
    }

    /** Instant metadata via oEmbed (title/thumbnail/author). Null if unsupported/fails. */
    public static JSONObject oembed(String url) {
        String u = Engine.normalizeUrl(url);
        String ep = null;
        try {
            String enc = URLEncoder.encode(u, "UTF-8");
            String host = new URL(u).getHost().toLowerCase();
            if (host.contains("youtube") || host.contains("youtu.be"))
                ep = "https://www.youtube.com/oembed?format=json&url=" + enc;
            else if (host.contains("tiktok"))
                ep = "https://www.tiktok.com/oembed?url=" + enc;
            else if (host.contains("vimeo"))
                ep = "https://vimeo.com/api/oembed.json?url=" + enc;
            else if (host.contains("dailymotion") || host.contains("dai.ly"))
                ep = "https://www.dailymotion.com/services/oembed?format=json&url=" + enc;
            else if (host.contains("twitter") || host.equals("x.com") || host.endsWith(".x.com"))
                ep = "https://publish.twitter.com/oembed?omit_script=1&url=" + enc;
            else if (host.contains("facebook") || host.contains("fb.watch"))
                ep = "https://www.facebook.com/plugins/video/oembed.json/?url=" + enc;
            else if (host.contains("instagram"))
                ep = "https://api.instagram.com/oembed/?url=" + enc;
            if (ep == null) return null;
            JSONObject j = getJson(ep);
            JSONObject out = new JSONObject();
            out.put("title", j.optString("title"));
            out.put("thumbnail", j.optString("thumbnail_url"));
            out.put("uploader", j.optString("author_name"));
            out.put("duration", j.optDouble("duration"));
            out.put("_fast_meta", true);
            return out;
        } catch (Throwable e) { return null; }
    }

    /**
     * YouTube full fast analysis via InnerTube ANDROID_VR client: direct URLs for
     * progressive + adaptive (avc1/vp9/av01 video, mp4a/opus audio). Null on failure
     * (age-gate, private, cipher-only, network) -> caller falls back to yt-dlp.
     */
    // InnerTube clients tried in order; VM-tested 2026-12-30: ANDROID_VR returns
    // direct URLs and Range GET -> 206; IOS/ANDROID precondition-fail, TV/MWEB
    // unplayable, MUSIC login-required from VM, but they may work on-device/IPs,
    // so keep as fallbacks. Each format carries _ua of its issuing client.
    private static final String[][] CLIENTS = {
        {"ANDROID_VR","1.60.19",STREAM_UA,
         "\"deviceMake\":\"Oculus\",\"deviceModel\":\"Quest 3\",\"androidSdkVersion\":32"},
        {"IOS","19.45.4","com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X)",
         "\"deviceMake\":\"Apple\",\"deviceModel\":\"iPhone16,2\",\"osName\":\"iPhone\",\"osVersion\":\"17.5.1.21F90\""},
        {"ANDROID","19.44.38","com.google.android.youtube/19.44.38 (Linux; U; Android 11) gzip",
         "\"androidSdkVersion\":30,\"osName\":\"Android\",\"osVersion\":\"11\""},
        {"TVHTML5","7.20240724.13.00","Mozilla/5.0 (SMART-TV; Linux; Tizen 6.5) AppleWebkit/538.1 SamsungBrowser/1.1 TV Safari/538.1",""},
        {"MWEB","2.20240726.01.00","Mozilla/5.0 (iPhone; CPU iPhone OS 17_5_1 like Mac OS X) AppleWebKit/605.1.15 Version/17.5 Mobile/15E148 Safari/604.1",""},
        {"ANDROID_MUSIC","7.27.52","com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 11) gzip",
         "\"androidSdkVersion\":30"},
    };
    private static volatile int preferredClient = 0;

    public static JSONObject youtube(String url) {
        String id = youtubeId(url);
        if (id == null) return null;
        JSONObject hit = cached(url);
        if (hit != null && hit.optJSONArray("formats") != null) return hit;
        // race order: preferred first, then the rest; first with probe-OK formats wins
        for (int k = 0; k < CLIENTS.length; k++) {
            int ci = (preferredClient + k) % CLIENTS.length;
            JSONObject out = youtubeClient(id, ci);
            if (out != null && probeOk(out)) {
                preferredClient = ci;
                putCache(url, out);
                return out;
            }
            if (out != null && k == CLIENTS.length - 1) { putCache(url, out); return out; }
        }
        return null;
    }

    private static JSONObject youtubeClient(String id, int ci) {
        try {
            String[] c = CLIENTS[ci];
            String body = "{\"context\":{\"client\":{\"clientName\":\"" + c[0] + "\","
                    + "\"clientVersion\":\"" + c[1] + "\",\"hl\":\"en\",\"gl\":\"US\""
                    + (c[3].isEmpty() ? "" : "," + c[3]) + "}},"
                    + "\"videoId\":\"" + id + "\",\"contentCheckOk\":true,\"racyCheckOk\":true}";
            JSONObject d = new JSONObject(http("POST",
                    "https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body, c[2]));
            JSONObject out = parseYoutube(d, id);
            if (out != null) {
                out.put("_client", c[0]);
                JSONArray fm = out.optJSONArray("formats");
                if (fm != null) for (int i = 0; i < fm.length(); i++) {
                    JSONObject fo = fm.optJSONObject(i);
                    if (fo != null) { fo.put("_ua", c[2]); fo.put("_client", c[0]); }
                }
            }
            return out;
        } catch (Throwable e) { return null; }
    }

    /** Probe best audio URL with Range bytes=0-1023; 206/200 = downloadable (not 403). */
    private static boolean probeOk(JSONObject info) {
        try {
            JSONArray fm = info.optJSONArray("formats");
            String url = null, ua = STREAM_UA; int best = -1;
            if (fm != null) for (int i = 0; i < fm.length(); i++) {
                JSONObject fo = fm.optJSONObject(i);
                if (fo != null && "none".equals(fo.optString("vcodec"))
                        && fo.optString("acodec").startsWith("mp4a")
                        && fo.optInt("tbr") > best && !fo.optString("url").isEmpty()) {
                    best = fo.optInt("tbr"); url = fo.optString("url");
                    ua = fo.optString("_ua", STREAM_UA);
                }
            }
            if (url == null) return true; // no audio to probe; accept
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(4000); c.setReadTimeout(6000);
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("Range", "bytes=0-1023");
            int code = c.getResponseCode();
            try { c.getInputStream().close(); } catch (Throwable ignored) { }
            c.disconnect();
            return code == 206 || code == 200;
        } catch (Throwable e) { return false; }
    }

    /** Bypass cache and fetch fresh stream URLs (googlevideo URLs expire / 403 when stale). */
    public static JSONObject refresh(String url) {
        CACHE.remove(Engine.normalizeUrl(url));
        return youtube(url);
    }

    /** Parse InnerTube player response (unit-testable offline). */
    static JSONObject parseYoutube(JSONObject d, String id) {
        try {
            JSONObject ps = d.optJSONObject("playabilityStatus");
            if (ps == null || !"OK".equals(ps.optString("status"))) return null;
            JSONObject sd = d.optJSONObject("streamingData");
            JSONObject vd = d.optJSONObject("videoDetails");
            if (sd == null || vd == null) return null;
            JSONArray fmts = new JSONArray();
            JSONArray prog = sd.optJSONArray("formats");
            if (prog != null) for (int i = 0; i < prog.length(); i++) {
                JSONObject f = prog.optJSONObject(i);
                if (f == null || f.optString("url").isEmpty()) continue; // ciphered: skip
                fmts.put(conv(f, true));
            }
            JSONArray ad = sd.optJSONArray("adaptiveFormats");
            if (ad != null) for (int i = 0; i < ad.length(); i++) {
                JSONObject f = ad.optJSONObject(i);
                if (f == null || f.optString("url").isEmpty()) continue;
                fmts.put(conv(f, false));
            }
            if (fmts.length() == 0) return null;
            JSONObject out = new JSONObject();
            out.put("id", id);
            out.put("title", vd.optString("title"));
            out.put("duration", vd.optDouble("lengthSeconds"));
            out.put("uploader", vd.optString("author"));
            String thumb = "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
            JSONObject th = vd.optJSONObject("thumbnail");
            if (th != null) {
                JSONArray ths = th.optJSONArray("thumbnails");
                if (ths != null && ths.length() > 0)
                    thumb = ths.optJSONObject(ths.length() - 1).optString("url", thumb);
            }
            out.put("thumbnail", thumb);
            out.put("formats", fmts);
            out.put("_fast", true);
            return out;
        } catch (Throwable e) { return null; }
    }

    private static JSONObject conv(JSONObject f, boolean progressive) throws Exception {
        String mime = f.optString("mimeType"); // video/mp4; codecs="avc1.640028"
        String ext = mime.contains("/") ? mime.substring(mime.indexOf('/') + 1).split(";")[0].trim() : "";
        String codec = "";
        Matcher m = Pattern.compile("codecs=\"([^\"]+)\"").matcher(mime);
        if (m.find()) codec = m.group(1);
        boolean isVideo = mime.startsWith("video/");
        JSONObject o = new JSONObject();
        o.put("format_id", String.valueOf(f.optInt("itag")));
        o.put("url", f.optString("url"));
        o.put("ext", ext);
        o.put("width", f.optInt("width"));
        o.put("height", f.optInt("height"));
        o.put("vcodec", isVideo ? codec : "none");
        o.put("acodec", !isVideo ? codec : (progressive ? "mp4a" : "none"));
        o.put("filesize", f.optLong("contentLength"));
        o.put("tbr", f.optInt("bitrate") / 1000);
        o.put("_direct", true);
        o.put("_progressive", progressive);
        return o;
    }

    /**
     * Pick direct stream URLs for a download. Returns {videoUrl, audioUrl} where
     * audioUrl may be "" for progressive single file, or null if not possible
     * (caller uses yt-dlp). MP4: avc1 video + mp4a audio (MediaMuxer-copyable).
     * WEBM: vp9 + opus. M4A/MP3: mp4a audio only (MP3 converted on-device by FFmpeg;
     * routing YouTube MP3 to yt-dlp gave HTTP 403). MKV: null (yt-dlp).
     */
    public static String[] pickDirect(JSONObject info, String fmt, int maxHeight) {
        if (info == null) return null;
        JSONArray fmts = info.optJSONArray("formats");
        if (fmts == null) return null;
        if ("m4a".equals(fmt) || "mp3".equals(fmt)) {
            JSONObject best = null;
            for (int i = 0; i < fmts.length(); i++) {
                JSONObject f = fmts.optJSONObject(i);
                if (f == null || !f.optBoolean("_direct")) continue;
                if (f.optString("acodec").startsWith("mp4a") && "none".equals(f.optString("vcodec")))
                    if (best == null || f.optInt("tbr") > best.optInt("tbr")) best = f;
            }
            return best == null ? null : new String[]{"", best.optString("url"), best.optString("_ua", STREAM_UA)};
        }
        if (!"mp4".equals(fmt) && !"webm".equals(fmt)) return null;
        String vPref = "mp4".equals(fmt) ? "avc1" : "vp9";
        String aPref = "mp4".equals(fmt) ? "mp4a" : "opus";
        JSONObject bestV = null, bestA = null, bestProg = null;
        for (int i = 0; i < fmts.length(); i++) {
            JSONObject f = fmts.optJSONObject(i);
            if (f == null || !f.optBoolean("_direct")) continue;
            int h = f.optInt("height");
            if (f.optBoolean("_progressive") && "mp4".equals(fmt)
                    && (maxHeight == 0 || h <= maxHeight) && h > 0 && maxHeight > 0 && maxHeight <= h + 60)
                if (bestProg == null || h > bestProg.optInt("height")) bestProg = f;
            if (!"none".equals(f.optString("vcodec")) && f.optString("vcodec").startsWith(vPref)
                    && h > 0 && (maxHeight == 0 || h <= maxHeight))
                if (bestV == null || h > bestV.optInt("height")
                        || (h == bestV.optInt("height") && f.optInt("tbr") > bestV.optInt("tbr"))) bestV = f;
            if ("none".equals(f.optString("vcodec")) && f.optString("acodec").startsWith(aPref))
                if (bestA == null || f.optInt("tbr") > bestA.optInt("tbr")) bestA = f;
        }
        // progressive single file only when user asked <= its height (no quality loss)
        if (bestProg != null && (bestV == null || bestV.optInt("height") <= bestProg.optInt("height")))
            return new String[]{bestProg.optString("url"), "", bestProg.optString("_ua", STREAM_UA)};
        if (bestV != null && bestA != null)
            return new String[]{bestV.optString("url"), bestA.optString("url"), bestV.optString("_ua", STREAM_UA)};
        return null;
    }
}

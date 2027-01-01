package dz.smartvideo.downloader;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import com.yausername.ffmpeg.FFmpeg;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONObject;

/** Real on-device engine: yt-dlp (Python) + FFmpeg, bundled via youtubedl-android. */
public final class Engine {
    private static volatile boolean ready = false;
    public static final String[] FORMATS = {"mp4", "mkv", "webm", "mp3", "m4a"};

    public static synchronized void init(Context c) throws Exception {
        if (ready) return;
        YoutubeDL.getInstance().init(c.getApplicationContext());
        FFmpeg.getInstance().init(c.getApplicationContext());
        ready = true;
    }
    public static boolean isReady() { return ready; }

    // ---- fast single-extraction analysis + in-memory cache ----
    private static final Map<String, JSONObject> CACHE =
            java.util.Collections.synchronizedMap(new LinkedHashMap<String, JSONObject>(16, 0.75f, true) {
                protected boolean removeEldestEntry(Map.Entry<String, JSONObject> eldest) { return size() > 20; }
            });
    public static JSONObject cached(String url) { return CACHE.get(normalizeUrl(url)); }

    /**
     * ONE yt-dlp run for everything: --flat-playlist --dump-single-json.
     * Playlist/page -> entries[] listed instantly without extracting each video
     * (the old --no-playlist getInfo forced full extraction and hid multi-videos).
     * Single video -> full info incl. real formats in the same run.
     * Light retries/timeout for analysis (download keeps strong retries).
     */
    public static JSONObject analyze(Context c, String url) throws Exception {
        String u = normalizeUrl(url);
        JSONObject hit = CACHE.get(u);
        if (hit != null) return hit;
        init(c);
        YoutubeDLRequest rq = new YoutubeDLRequest(u);
        rq.addOption("--flat-playlist");
        rq.addOption("--dump-single-json");
        rq.addOption("--skip-download");
        rq.addOption("--no-warnings");
        rq.addOption("--socket-timeout", "15");
        rq.addOption("--retries", "2");
        rq.addOption("--extractor-retries", "2");
        String out = YoutubeDL.getInstance().execute(rq).getOut();
        int i = out.indexOf('{');
        if (i < 0) throw new Exception("no info");
        JSONObject j = new JSONObject(out.substring(i));
        // flat single-video from some extractors may omit formats: one full fetch only then
        org.json.JSONArray entries = j.optJSONArray("entries");
        boolean multi = entries != null && entries.length() > 1;
        if (!multi && j.optJSONArray("formats") == null && j.optString("url").isEmpty()) {
            YoutubeDLRequest full = new YoutubeDLRequest(u);
            full.addOption("--no-playlist"); full.addOption("--dump-single-json");
            full.addOption("--skip-download"); full.addOption("--no-warnings");
            full.addOption("--socket-timeout", "15"); full.addOption("--retries", "2");
            String o2 = YoutubeDL.getInstance().execute(full).getOut();
            int k = o2.indexOf('{');
            if (k >= 0) j = new JSONObject(o2.substring(k));
        }
        CACHE.put(u, j);
        return j;
    }
    public static boolean isAudio(String fmt) { return "mp3".equals(fmt) || "m4a".equals(fmt); }
    public static String mime(String fmt) {
        if ("mp3".equals(fmt)) return "audio/mpeg";
        if ("m4a".equals(fmt)) return "audio/mp4";
        if ("mkv".equals(fmt)) return "video/x-matroska";
        if ("webm".equals(fmt)) return "video/webm";
        return "video/mp4";
    }

    /** Weekly non-blocking yt-dlp update (Facebook/Instagram extractors break often). */
    public static void maybeUpdate(final Context c, final boolean force, final Runnable done) {
        new Thread(new Runnable() { public void run() {
            try {
                SharedPreferences p = c.getSharedPreferences("svd", Context.MODE_PRIVATE);
                long last = p.getLong("ytdlp_update", 0);
                if (!force && System.currentTimeMillis() - last < 7L * 24 * 3600 * 1000) return;
                init(c);
                YoutubeDL.getInstance().updateYoutubeDL(c.getApplicationContext(),
                        YoutubeDL.UpdateChannel.STABLE.INSTANCE);
                p.edit().putLong("ytdlp_update", System.currentTimeMillis()).apply();
            } catch (Throwable ignored) {
            } finally { if (done != null) done.run(); }
        } }).start();
    }

    /** Normalize share/short URLs (fb.watch, m.facebook, tracking params) for the extractor. */
    public static String normalizeUrl(String url) {
        if (url == null) return "";
        String u = url.trim();
        u = u.replace("://m.facebook.com/", "://www.facebook.com/")
             .replace("://mbasic.facebook.com/", "://www.facebook.com/")
             .replace("://web.facebook.com/", "://www.facebook.com/");
        // drop common tracking params, keep meaningful ones (v=, id=...)
        u = u.replaceAll("([?&])(fbclid|igshid|igsh|si|feature|mibextid|rdid|share_url)=[^&]*", "$1");
        u = u.replaceAll("[?&]+$", "").replace("?&", "?").replaceAll("&&+", "&");
        return u;
    }

    public static String platform(String url) {
        String u = url.toLowerCase();
        if (u.contains("youtube.") || u.contains("youtu.be")) return "YouTube";
        if (u.contains("facebook.") || u.contains("fb.watch") || u.contains("fb.com")) return "Facebook";
        if (u.contains("instagram.")) return "Instagram";
        if (u.contains("tiktok.")) return "TikTok";
        if (u.contains("twitter.") || u.contains("x.com")) return "X";
        if (u.contains("vimeo.")) return "Vimeo";
        if (u.contains("dailymotion.") || u.contains("dai.ly")) return "Dailymotion";
        return "Web";
    }

    /**
     * Video formats always require a real video stream + audio, merged by FFmpeg.
     * MP4 prefers H.264/AAC, WEBM prefers VP9/Opus, MKV keeps best streams. Never audio-only.
     */
    public static YoutubeDLRequest buildRequest(String url, String fmt, int maxHeight, File outDir, String baseName) {
        YoutubeDLRequest r = new YoutubeDLRequest(normalizeUrl(url));
        r.addOption("--no-playlist");
        r.addOption("--continue");
        r.addOption("--no-mtime");
        r.addOption("--retries", "10");
        r.addOption("--fragment-retries", "10");
        r.addOption("--extractor-retries", "5");
        r.addOption("--socket-timeout", "30");
        r.addOption("--concurrent-fragments", "8"); // parallel fragment download (HLS/DASH)
        r.addOption("--http-chunk-size", "1M"); // avoid throttling on chunked CDNs
        r.addOption("--no-warnings");
        r.addOption("-o", new File(outDir, baseName + ".%(ext)s").getAbsolutePath());
        String h = maxHeight > 0 ? "[height<=" + maxHeight + "]" : "";
        if ("YouTube".equals(platform(url))) {
            // 403 workaround: try several player clients, android_vr first (unciphered URLs)
            r.addOption("--extractor-args",
                    "youtube:player_client=android_vr,ios,web_safari,tv");
        }
        if (isAudio(fmt)) {
            r.addOption("-f", "bestaudio[ext=m4a]/bestaudio/best");
            r.addOption("-x");
            r.addOption("--audio-format", fmt);
            r.addOption("--audio-quality", "0");
        } else if ("webm".equals(fmt)) {
            r.addOption("-f", "bestvideo" + h + "[vcodec^=vp9]+bestaudio[acodec^=opus]"
                    + "/bestvideo" + h + "[vcodec!=none]+bestaudio[acodec!=none]"
                    + "/best" + h + "[vcodec!=none][acodec!=none]/best" + h);
            r.addOption("-S", "vcodec:vp9,acodec:opus");
            r.addOption("--merge-output-format", "webm");
            r.addOption("--remux-video", "webm");
        } else if ("mkv".equals(fmt)) {
            r.addOption("-f", "bestvideo" + h + "[vcodec!=none]+bestaudio[acodec!=none]"
                    + "/best" + h + "[vcodec!=none][acodec!=none]/best" + h);
            r.addOption("--merge-output-format", "mkv");
            r.addOption("--remux-video", "mkv");
        } else { // mp4
            r.addOption("-f", "bestvideo" + h + "[vcodec^=avc1]+bestaudio[acodec^=mp4a]"
                    + "/bestvideo" + h + "[vcodec!=none]+bestaudio[acodec!=none]"
                    + "/best" + h + "[vcodec!=none][acodec!=none]"
                    + "/bestvideo" + h + "[vcodec!=none]+bestaudio/best" + h);
            r.addOption("-S", "vcodec:h264,acodec:aac");
            r.addOption("--merge-output-format", "mp4");
            r.addOption("--remux-video", "mp4");
        }
        return r;
    }
    public static YoutubeDLRequest buildRequest(String url, boolean mp3, int maxHeight, File outDir, String baseName) {
        return buildRequest(url, mp3 ? "mp3" : "mp4", maxHeight, outDir, baseName);
    }

    /** Verify tracks: video formats must have video+audio, audio formats an audio track. */
    public static String verify(Context c, File f, String fmt) {
        if (f == null || !f.exists() || f.length() == 0) return "empty";
        boolean hasVideo = false, hasAudio = false;
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(f.getAbsolutePath());
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (mime == null) continue;
                if (mime.startsWith("video/")) hasVideo = true;
                if (mime.startsWith("audio/")) hasAudio = true;
            }
        } catch (Throwable e) {
            // MKV/WEBM variants MediaExtractor may reject; trust non-empty merged file there
            if ("mkv".equals(fmt) || "webm".equals(fmt)) return null;
            return "unreadable";
        } finally { ex.release(); }
        if (isAudio(fmt)) return hasAudio ? null : "no-audio";
        if (!hasVideo) return "no-video";
        if (!hasAudio) return "no-audio";
        return null;
    }
    public static String verify(Context c, File f, boolean mp3) { return verify(c, f, mp3 ? "mp3" : "mp4"); }

    /**
     * Publish into Downloads/SmartVideoDownloader via MediaStore.Downloads (API 29+).
     * NOTE: Video/Audio collections reject the Download/ relative path ("Primary directory
     * Download not allowed ... allowed [DCIM, Movies, Pictures]") — that was the 2.0.1 bug.
     * Fallbacks: Movies/ (video) or Music/ (audio). Returns null if all fail (caller keeps file).
     */
    public static Uri saveToDownloads(Context c, File f, String displayName, String fmt) {
        // 1) Downloads collection -> Download/SmartVideoDownloader, gallery-visible
        try {
            Uri u = insert(c, f, displayName, fmt,
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    Environment.DIRECTORY_DOWNLOADS + "/SmartVideoDownloader");
            if (u != null) return u;
        } catch (Throwable ignored) { }
        // 2) Movies / Music collections with their allowed primary directories
        try {
            Uri collection = isAudio(fmt)
                    ? MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            String rel = (isAudio(fmt) ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_MOVIES)
                    + "/SmartVideoDownloader";
            return insert(c, f, displayName, fmt, collection, rel);
        } catch (Throwable ignored) { return null; }
    }
    private static Uri insert(Context c, File f, String displayName, String fmt, Uri collection, String relPath) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime(fmt));
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = c.getContentResolver().insert(collection, v);
        if (uri == null) return null;
        try {
            InputStream in = new FileInputStream(f);
            OutputStream out = c.getContentResolver().openOutputStream(uri);
            if (out == null) { in.close(); throw new Exception("no output stream"); }
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close(); out.close();
        } catch (Throwable e) {
            try { c.getContentResolver().delete(uri, null, null); } catch (Throwable ignored) { }
            throw e instanceof Exception ? (Exception) e : new Exception(e);
        }
        v.clear(); v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        c.getContentResolver().update(uri, v, null, null);
        return uri;
    }
    public static Uri saveToDownloads(Context c, File f, String displayName, boolean mp3) {
        return saveToDownloads(c, f, displayName, mp3 ? "mp3" : "mp4");
    }

    /** Locate bundled FFmpeg binary (extracted by youtubedl-android, else native lib). */
    public static File findFfmpeg(Context c) throws Exception {
        init(c);
        File root = new File(c.getNoBackupFilesDir(), "youtubedl-android/packages/ffmpeg");
        File found = findNamed(root, "ffmpeg", 4);
        if (found != null) return found;
        File lib = new File(c.getApplicationInfo().nativeLibraryDir, "libffmpeg.so");
        if (lib.exists()) return lib;
        throw new Exception("ffmpeg not found");
    }
    private static File findNamed(File dir, String name, int depth) {
        if (dir == null || depth < 0 || !dir.isDirectory()) return null;
        File[] fs = dir.listFiles();
        if (fs == null) return null;
        for (File f : fs) if (f.isFile() && name.equals(f.getName())) return f;
        for (File f : fs) {
            File r = findNamed(f, name, depth - 1);
            if (r != null) return r;
        }
        return null;
    }

    /** Convert downloaded m4a/aac to MP3 with bundled FFmpeg (no yt-dlp, no Python). */
    public static void convertToMp3(Context c, File in, File out) throws Exception {
        File ff = findFfmpeg(c);
        if (out.exists()) out.delete();
        ProcessBuilder pb = new ProcessBuilder(ff.getAbsolutePath(), "-y",
                "-i", in.getAbsolutePath(), "-vn",
                "-codec:a", "libmp3lame", "-q:a", "2", out.getAbsolutePath());
        pb.environment().put("LD_LIBRARY_PATH", c.getApplicationInfo().nativeLibraryDir);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        // drain output so ffmpeg never blocks on a full pipe
        Thread drain = new Thread(new Runnable() { public void run() {
            try {
                java.io.InputStream s = p.getInputStream();
                byte[] b = new byte[8192];
                while (s.read(b) > 0) { }
            } catch (Throwable ignored) { }
        } });
        drain.start();
        int code = p.waitFor();
        drain.join(2000);
        if (code != 0 || !out.exists() || out.length() == 0)
            throw new Exception("ffmpeg mp3 conversion failed (" + code + ")");
    }

    public static String sanitize(String s) {
        if (s == null || s.trim().isEmpty()) return "video";
        String r = s.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (r.length() > 80) r = r.substring(0, 80).trim();
        return r.isEmpty() ? "video" : r;
    }

    // ---- history (title \t uri \t format \t time), newest first, max 100 ----
    public static void addHistory(Context c, String title, String uri, String fmt) {
        SharedPreferences p = c.getSharedPreferences("svd", Context.MODE_PRIVATE);
        String old = p.getString("history", "");
        String line = title.replace("\t", " ").replace("\n", " ") + "\t" + uri + "\t" + fmt + "\t" + System.currentTimeMillis();
        List<String> lines = new ArrayList<String>();
        lines.add(line);
        if (!old.isEmpty()) for (String s : old.split("\n")) if (lines.size() < 100) lines.add(s);
        StringBuilder sb = new StringBuilder();
        for (String s : lines) { if (sb.length() > 0) sb.append("\n"); sb.append(s); }
        p.edit().putString("history", sb.toString()).apply();
    }
    public static void addHistory(Context c, String title, String uri, boolean mp3) {
        addHistory(c, title, uri, mp3 ? "mp3" : "mp4");
    }
    public static List<String[]> history(Context c) {
        List<String[]> out = new ArrayList<String[]>();
        String h = c.getSharedPreferences("svd", Context.MODE_PRIVATE).getString("history", "");
        if (!h.isEmpty()) for (String s : h.split("\n")) out.add(s.split("\t", -1));
        return out;
    }
    public static void clearHistory(Context c) {
        c.getSharedPreferences("svd", Context.MODE_PRIVATE).edit().remove("history").apply();
    }
}

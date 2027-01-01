package dz.smartvideo.downloader;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import kotlin.Unit;
import kotlin.jvm.functions.Function3;

public class DownloadService extends Service {
    public static final String ACTION_ADD = "dz.smartvideo.ADD";
    public static final String CH = "downloads";

    public static class Task {
        public String id, url, title, status = "waiting", error = "", uri = "";
        public boolean mp3; public String fmt = "mp4"; public int height; public float progress = 0;
        public String directVideo = "", directAudio = "", directUa = ""; // fast-path stream URLs (no Python)
        public volatile boolean cancelled = false, paused = false;
    }
    public interface Listener { void onChanged(); }
    public static final List<Task> TASKS = new ArrayList<Task>();
    public static Listener listener;
    private static DownloadService instance;
    private ExecutorService pool = Executors.newFixedThreadPool(2); // parallel downloads

    public static void enqueue(Context c, String url, String title, String fmt, int height) {
        enqueue(c, url, title, fmt, height, null);
    }
    public static void enqueue(Context c, String url, String title, String fmt, int height, String[] direct) {
        Task t = new Task();
        t.id = "dl" + System.currentTimeMillis() + (int) (Math.random() * 1000);
        t.url = Engine.normalizeUrl(url); t.title = title; t.fmt = fmt; t.mp3 = Engine.isAudio(fmt); t.height = height;
        if (direct != null) { t.directVideo = direct[0]; t.directAudio = direct[1]; if (direct.length > 2) t.directUa = direct[2]; }
        synchronized (TASKS) { TASKS.add(0, t); }
        Intent i = new Intent(c, DownloadService.class);
        i.setAction(ACTION_ADD); i.putExtra("id", t.id);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        notifyUi();
    }
    public static void pauseTask(Task t) {
        t.paused = true; t.status = "paused";
        YoutubeDL.getInstance().destroyProcessById(t.id);
        notifyUi();
    }
    public static void cancelTask(Task t) {
        t.cancelled = true; t.status = "failed"; t.error = I18n.t("cancel");
        YoutubeDL.getInstance().destroyProcessById(t.id);
        notifyUi();
    }
    public static void resumeTask(Context c, Task t) {
        t.paused = false; t.cancelled = false; t.status = "waiting"; t.progress = 0;
        Intent i = new Intent(c, DownloadService.class);
        i.setAction(ACTION_ADD); i.putExtra("id", t.id);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        notifyUi();
    }
    static void notifyUi() { if (listener != null) listener.onChanged(); }
    private static Task find(String id) {
        synchronized (TASKS) { for (Task t : TASKS) if (t.id.equals(id)) return t; }
        return null;
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate(); instance = this;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CH, "Downloads", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startFg(I18n.t("downloading"), 0);
        if (intent != null && ACTION_ADD.equals(intent.getAction())) {
            final Task t = find(intent.getStringExtra("id"));
            if (t != null) pool.execute(new Runnable() { public void run() { runTask(t); } });
        }
        return START_STICKY;
    }

    private void runTask(final Task t) {
        try {
            if (!t.directVideo.isEmpty() || !t.directAudio.isEmpty()) {
                try { runDirect(t); return; }
                catch (Throwable directFail) {
                    if (t.paused || t.cancelled) { notifyUi(); stopIfIdle(); return; }
                    // stale googlevideo URL -> 403: fetch fresh URLs once and retry direct
                    if (tryFreshDirect(t)) return;
                    t.directVideo = ""; t.directAudio = ""; t.progress = 0; // fall back to yt-dlp
                }
            }
            try {
            Engine.init(this);
            t.status = "downloading"; notifyUi();
            File dir = new File(getExternalFilesDir(null), "tmp/" + t.id);
            dir.mkdirs();
            String base = Engine.sanitize(t.title);
            YoutubeDLRequest req = Engine.buildRequest(t.url, t.fmt, t.height, dir, base);
            YoutubeDL.getInstance().execute(req, t.id, new Function3<Float, Long, String, Unit>() {
                public Unit invoke(Float p, Long eta, String line) {
                    if (p != null && p >= 0) {
                        t.progress = p;
                        if (instance != null) instance.startFg(t.title, (int) p.floatValue());
                        notifyUi();
                    }
                    return Unit.INSTANCE;
                }
            });
            if (t.paused) { t.status = "paused"; notifyUi(); return; }
            if (t.cancelled) { notifyUi(); return; }
            t.status = "merging"; notifyUi();
            File out = null;
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) {
                String n = f.getName().toLowerCase();
                if (t.mp3 ? n.endsWith(".mp3") : n.endsWith(".mp4")) { out = f; break; }
            }
            if (files != null) for (File f : files) {
                String n = f.getName().toLowerCase();
                if (n.endsWith("." + t.fmt)) { out = f; break; }
            }
            if (out == null && files != null) for (File f : files)
                if (!f.getName().endsWith(".part") && !f.getName().endsWith(".ytdl")) out = f;
            String err = Engine.verify(this, out, t.fmt);
            if (err != null) {
                t.status = "failed";
                t.error = "no-video".equals(err) ? I18n.t("no_video") : err;
                notifyUi(); return;
            }
            String name = base + "." + t.fmt;
            Uri uri = Engine.saveToDownloads(this, out, name, t.fmt);
            if (uri != null) {
                t.uri = uri.toString();
                out.delete();
            } else {
                // never lose the file: keep app copy, history points to it
                t.uri = Uri.fromFile(out).toString();
                t.error = I18n.t("saved_in_app");
            }
            t.status = "done"; t.progress = 100;
            Engine.addHistory(this, t.title, t.uri, t.fmt);
            notifyDone(t);
            } catch (Throwable ytdlpFail) {
                if (t.paused || t.cancelled) throw ytdlpFail;
                // yt-dlp 403 (e.g. YouTube MP3): fresh InnerTube URLs + direct download
                if (tryFreshDirect(t)) return;
                throw ytdlpFail;
            }
        } catch (Throwable e) {
            if (t.paused) t.status = "paused";
            else if (t.cancelled) t.status = "failed";
            else { t.status = "failed"; t.error = friendly(String.valueOf(e.getMessage())); }
        }
        notifyUi();
        stopIfIdle();
    }


    /** Re-fetch fresh InnerTube stream URLs and retry direct download once. */
    private boolean tryFreshDirect(final Task t) {
        if (Fast.youtubeId(t.url) == null) return false;
        try {
            org.json.JSONObject info = Fast.refresh(t.url);
            String[] d = Fast.pickDirect(info, t.fmt, t.height);
            if (d == null) return false;
            t.directVideo = d[0]; t.directAudio = d[1]; if (d.length > 2) t.directUa = d[2]; t.progress = 0;
            runDirect(t);
            return true;
        } catch (Throwable e) {
            return t.paused || t.cancelled;
        }
    }

    // ---- FAST direct download: HttpURLConnection + Range resume, MediaMuxer merge ----
    private void runDirect(final Task t) throws Exception {
        t.status = "downloading"; notifyUi();
        File dir = new File(getExternalFilesDir(null), "tmp/" + t.id); dir.mkdirs();
        String base = Engine.sanitize(t.title);
        File out = new File(dir, base + "." + t.fmt);
        if (!t.directVideo.isEmpty() && !t.directAudio.isEmpty()) {
            File vf = new File(dir, "v.part"), af = new File(dir, "a.part");
            // parallel video+audio
            final Exception[] err = new Exception[1];
            Thread at = new Thread(new Runnable() { public void run() {
                try { downloadFile(t, t.directAudio, af, 0.15f, 0.95f); }
                catch (Exception e) { err[0] = e; } } });
            at.start();
            downloadFile(t, t.directVideo, vf, 0f, 0.9f);
            at.join();
            if (err[0] != null) throw err[0];
            if (t.paused || t.cancelled) { t.status = t.paused ? "paused" : "failed"; notifyUi(); return; }
            t.status = "merging"; t.progress = 96; notifyUi();
            mux(vf, af, out, t.fmt);
            vf.delete(); af.delete();
        } else if ("mp3".equals(t.fmt) && !t.directAudio.isEmpty()) {
            // YouTube MP3: direct m4a stream + on-device FFmpeg conversion (no yt-dlp 403)
            File src = new File(dir, "src.m4a");
            downloadFile(t, t.directAudio, src, 0f, 0.9f);
            if (t.paused || t.cancelled) { t.status = t.paused ? "paused" : "failed"; notifyUi(); return; }
            t.status = "merging"; t.progress = 94; notifyUi();
            Engine.convertToMp3(this, src, out);
            src.delete();
        } else {
            String u = !t.directVideo.isEmpty() ? t.directVideo : t.directAudio;
            downloadFile(t, u, out, 0f, 0.98f);
        }
        if (t.paused || t.cancelled) { t.status = t.paused ? "paused" : "failed"; notifyUi(); return; }
        String err = Engine.verify(this, out, t.fmt);
        if (err != null) throw new Exception(err);
        String name = base + "." + t.fmt;
        Uri uri = Engine.saveToDownloads(this, out, name, t.fmt);
        if (uri != null) { t.uri = uri.toString(); out.delete(); }
        else { t.uri = Uri.fromFile(out).toString(); t.error = I18n.t("saved_in_app"); }
        t.status = "done"; t.progress = 100;
        Engine.addHistory(this, t.title, t.uri, t.fmt);
        notifyDone(t); notifyUi(); stopIfIdle();
    }

    /**
     * Chunked Range download (1MB segments, always explicit Range). googlevideo
     * 403s/throttles open-ended or no-Range GETs (VM-verified: Range -> 206);
     * this mirrors yt-dlp --http-chunk-size. Resumes from existing file length.
     */
    private void downloadFile(final Task t, String url, File dest, float p0, float p1) throws Exception {
        long have = dest.exists() ? dest.length() : 0;
        long total = -1; long lastUi = 0;
        String host = new java.net.URL(url).getHost();
        String ua = (host.contains("googlevideo") || host.contains("youtube"))
                ? (t.directUa != null && !t.directUa.isEmpty() ? t.directUa : Fast.STREAM_UA)
                : "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36";
        java.io.FileOutputStream fos = new java.io.FileOutputStream(dest, have > 0);
        try {
            while (total < 0 || have < total) {
                if (t.paused || t.cancelled) throw new Exception("stopped");
                long end = have + 1048576 - 1;
                if (total > 0) end = Math.min(end, total - 1);
                java.net.HttpURLConnection c =
                        (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                c.setConnectTimeout(10000); c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", ua);
                c.setRequestProperty("Range", "bytes=" + have + "-" + end);
                int code = c.getResponseCode();
                if (code == 416) break; // already complete
                if (code != 200 && code != 206) { c.disconnect(); throw new Exception("HTTP " + code); }
                if (code == 200 && have > 0) { // server ignored Range: restart
                    fos.close(); fos = new java.io.FileOutputStream(dest, false); have = 0;
                }
                String cr = c.getHeaderField("Content-Range"); // bytes a-b/total
                if (cr != null && cr.contains("/")) {
                    try { total = Long.parseLong(cr.substring(cr.indexOf('/') + 1).trim()); }
                    catch (Throwable ignored) { }
                }
                if (total < 0 && c.getContentLengthLong() > 0)
                    total = (code == 206 ? have : 0) + c.getContentLengthLong();
                java.io.InputStream in = c.getInputStream();
                byte[] buf = new byte[131072]; int n; long chunkGot = 0;
                while ((n = in.read(buf)) > 0) {
                    if (t.paused || t.cancelled) { in.close(); throw new Exception("stopped"); }
                    fos.write(buf, 0, n); have += n; chunkGot += n;
                    if (total > 0 && System.currentTimeMillis() - lastUi > 250) {
                        lastUi = System.currentTimeMillis();
                        float p = p0 + (p1 - p0) * have / (float) total;
                        if (p > t.progress) t.progress = p * 100f;
                        if (instance != null) instance.startFg(t.title, (int) t.progress);
                        notifyUi();
                    }
                }
                in.close(); c.disconnect();
                if (chunkGot == 0) break;
                if (code == 200) break; // whole file in one response
            }
        } finally { fos.close(); }
        if (total > 0 && have < total) throw new Exception("incomplete");
    }

    /** Merge separate video+audio files without re-encoding (avc1+mp4a -> MP4, vp9+opus -> WEBM). */
    private void mux(File vf, File af, File out, String fmt) throws Exception {
        android.media.MediaExtractor ve = new android.media.MediaExtractor();
        android.media.MediaExtractor ae = new android.media.MediaExtractor();
        ve.setDataSource(vf.getAbsolutePath()); ae.setDataSource(af.getAbsolutePath());
        int vTrack = -1, aTrack = -1;
        for (int i = 0; i < ve.getTrackCount(); i++)
            if (String.valueOf(ve.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME)).startsWith("video/")) vTrack = i;
        for (int i = 0; i < ae.getTrackCount(); i++)
            if (String.valueOf(ae.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME)).startsWith("audio/")) aTrack = i;
        if (vTrack < 0 || aTrack < 0) throw new Exception("no tracks");
        ve.selectTrack(vTrack); ae.selectTrack(aTrack);
        int format = "webm".equals(fmt) ? android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                : android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4;
        android.media.MediaMuxer muxer = new android.media.MediaMuxer(out.getAbsolutePath(), format);
        int ov = muxer.addTrack(ve.getTrackFormat(vTrack));
        int oa = muxer.addTrack(ae.getTrackFormat(aTrack));
        muxer.start();
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(1024 * 1024);
        android.media.MediaCodec.BufferInfo bi = new android.media.MediaCodec.BufferInfo();
        boolean vDone = false, aDone = false;
        while (!vDone || !aDone) {
            long vt = vDone ? Long.MAX_VALUE : ve.getSampleTime();
            long at = aDone ? Long.MAX_VALUE : ae.getSampleTime();
            if (vt < 0) vDone = true;
            if (at < 0) aDone = true;
            if (vDone && aDone) break;
            if (!vDone && (aDone || vt <= at)) {
                bi.offset = 0; bi.size = ve.readSampleData(buf, 0);
                if (bi.size < 0) { vDone = true; continue; }
                bi.presentationTimeUs = Math.max(0, vt);
                bi.flags = (ve.getSampleFlags() & android.media.MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        ? android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                muxer.writeSampleData(ov, buf, bi); ve.advance();
            } else if (!aDone) {
                bi.offset = 0; bi.size = ae.readSampleData(buf, 0);
                if (bi.size < 0) { aDone = true; continue; }
                bi.presentationTimeUs = Math.max(0, at);
                bi.flags = 0;
                muxer.writeSampleData(oa, buf, bi); ae.advance();
            }
        }
        muxer.stop(); muxer.release(); ve.release(); ae.release();
    }

    static String friendly(String msg) {
        String m = msg == null ? "" : msg.toLowerCase();
        if (m.contains("login") || m.contains("sign in") || m.contains("cookies") || m.contains("private"))
            return I18n.t("login_required");
        if (m.contains("unsupported url") || m.contains("no video formats") || m.contains("unable to extract"))
            return I18n.t("unsupported");
        if (m.contains("drm")) return I18n.t("drm");
        if (m.contains("403") || m.contains("forbidden")) return I18n.t("download_403");
        return I18n.t("download_fail"); // never show raw engine errors to the user
    }
    private void stopIfIdle() {
        synchronized (TASKS) {
            for (Task t : TASKS)
                if ("downloading".equals(t.status) || "waiting".equals(t.status) || "merging".equals(t.status)) return;
        }
        stopForeground(true); stopSelf();
    }

    private Notification buildNotif(String text, int progress, boolean ongoing) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CH)
                .setContentTitle(I18n.t("app")).setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(pi).setOngoing(ongoing);
        if (ongoing) b.setProgress(100, progress, progress <= 0);
        return b.build();
    }
    private void startFg(String text, int progress) {
        try {
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(1, buildNotif(text, progress, true), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(1, buildNotif(text, progress, true));
        } catch (Throwable ignored) { }
    }
    private void notifyDone(Task t) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify((int) (System.currentTimeMillis() % 100000),
                buildNotif(I18n.t("done") + ": " + t.title, 100, false));
    }
}

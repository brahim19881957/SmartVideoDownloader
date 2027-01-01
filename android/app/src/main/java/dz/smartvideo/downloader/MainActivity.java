package dz.smartvideo.downloader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.CheckBox;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    private boolean dark;
    private int bg, card, fg, sub, accent = 0xFF0B3D91, gold = 0xFFC9A227; // logo royal blue / gold
    private EditText urlBox;
    private LinearLayout resultBox, queueBox, historyBox;
    private TextView statusTv;
    private JSONObject info;
    private final List<CheckBox> entryChecks = new ArrayList<CheckBox>();
    private final List<String[]> entryData = new ArrayList<String[]>(); // {url,title}
    private volatile boolean analyzing = false;
    private volatile int analyzeGen = 0;
    private String currentUrl = "";
    private int selHeight = 0; private String selFmt = "mp4";
    private final List<Button> formatBtns = new ArrayList<Button>();
    private final List<Button> qualityBtns = new ArrayList<Button>();
    private final List<Integer> qualityVals = new ArrayList<Integer>();

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
    private SharedPreferences prefs() { return getSharedPreferences("svd", MODE_PRIVATE); }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // start engine init immediately (parallel with UI build) so first analyze is fast
        new Thread(new Runnable() { public void run() {
            try { Engine.init(MainActivity.this); }
            catch (final Throwable e) { runOnUiThread(new Runnable() { public void run() {
                toast(I18n.t("engine_fail")); } }); }
        } }).start();
        Fast.initDisk(this);
        I18n.load(this);
        dark = prefs().getBoolean("dark", false);
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        buildUi();
        handleIntent(getIntent());
        if (!I18n.hasLang()) showLanguageChooser(true);
        // weekly engine update: delayed + never while analyzing, so it cannot slow the first fetch
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            public void run() { if (!analyzing) Engine.maybeUpdate(MainActivity.this, false, null); }
        }, 25000);
    }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); handleIntent(i); }
    @Override protected void onResume() {
        super.onResume();
        DownloadService.listener = new DownloadService.Listener() {
            public void onChanged() { runOnUiThread(new Runnable() { public void run() { refreshQueue(); } }); }
        };
        refreshQueue(); refreshHistory();
        prefetchClipboard();
    }
    private String lastPrefetch = "";
    private void prefetchClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData cd = cm.getPrimaryClip();
            if (cd == null || cd.getItemCount() == 0) return;
            final String u = extractUrl(String.valueOf(cd.getItemAt(0).coerceToText(this)));
            if (u == null || u.equals(lastPrefetch)) return;
            String cur = urlBox == null ? "" : extractUrl(urlBox.getText().toString());
            if (u.equals(cur)) return; // already shown
            lastPrefetch = u;
            // new link in clipboard -> fill + analyze immediately, no tap needed
            if (urlBox != null) { urlBox.setText(u); analyze(); }
        } catch (Throwable ignored) { }
    }
    @Override protected void onPause() { super.onPause(); DownloadService.listener = null; }

    private void handleIntent(Intent i) {
        if (i != null && Intent.ACTION_SEND.equals(i.getAction())) {
            String txt = i.getStringExtra(Intent.EXTRA_TEXT);
            String url = extractUrl(txt);
            if (url != null && urlBox != null) { urlBox.setText(url); analyze(); }
        }
    }
    private String extractUrl(String txt) {
        if (txt == null) return null;
        Matcher m = Pattern.compile("https?://[^\\s]+").matcher(txt);
        return m.find() ? m.group() : null;
    }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---------- UI helpers ----------
    private GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radius)); return g;
    }
    private TextView tv(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    private Button btn(String s, int color) {
        Button b = new Button(this);
        b.setText(s); b.setTextColor(Color.WHITE); b.setAllCaps(false);
        b.setBackground(round(color, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
        lp.setMargins(dp(4), dp(4), dp(4), dp(4)); b.setLayoutParams(lp);
        b.setPadding(dp(16), 0, dp(16), 0);
        return b;
    }
    private LinearLayout cardBox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(round(card, 16)); l.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(8), 0, dp(8)); l.setLayoutParams(lp);
        return l;
    }

    private void buildUi() {
        bg = dark ? 0xFF071A3D : 0xFFF2F5FB;
        card = dark ? 0xFF0E2A5C : Color.WHITE;
        fg = dark ? Color.WHITE : 0xFF0B2A5B;
        sub = dark ? 0xFFB9C6DE : 0xFF5A6B84;
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(bg);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        root.setLayoutDirection(I18n.isRtl() ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        scroll.addView(root);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackground(round(accent, 18));
        header.setPadding(dp(14), dp(14), dp(14), dp(14));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        logo.setLayoutParams(new LinearLayout.LayoutParams(dp(72), dp(72)));
        header.addView(logo);
        LinearLayout htxt = new LinearLayout(this);
        htxt.setOrientation(LinearLayout.VERTICAL);
        htxt.setPadding(dp(12), 0, dp(12), 0);
        htxt.addView(tv(I18n.t("app"), 20, Color.WHITE, true));
        htxt.addView(tv(I18n.t("dev") + "  •  " + I18n.t("version"), 13, 0xFFF3D27A, false));
        header.addView(htxt);
        root.addView(header);

        LinearLayout inputCard = cardBox();
        urlBox = new EditText(this);
        urlBox.setHint(I18n.t("hint")); urlBox.setTextColor(fg); urlBox.setHintTextColor(sub);
        urlBox.setSingleLine(false); urlBox.setMinLines(1);
        inputCard.addView(urlBox);
        urlBox.addTextChangedListener(new android.text.TextWatcher() {
            private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            private Runnable pending;
            public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            public void onTextChanged(CharSequence c, int a, int b, int d) { }
            public void afterTextChanged(android.text.Editable e) {
                if (pending != null) h.removeCallbacks(pending);
                final String u = extractUrl(e.toString());
                if (u == null) return;
                pending = new Runnable() { public void run() {
                    if (!Engine.normalizeUrl(u).equals(currentUrl)) analyze();
                } };
                h.postDelayed(pending, 250);
            }
        });
        LinearLayout row = new LinearLayout(this);
        Button paste = btn(I18n.t("paste"), 0xFF455A75);
        paste.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData cd = cm.getPrimaryClip();
            if (cd != null && cd.getItemCount() > 0) {
                String u = extractUrl(String.valueOf(cd.getItemAt(0).coerceToText(MainActivity.this)));
                if (u != null) { urlBox.setText(u); analyze(); }
            }
        } });
        Button analyze = btn(I18n.t("analyze"), accent);
        analyze.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { analyze(); } });
        Button settings = btn("⚙ " + I18n.t("settings"), gold);
        settings.setTextColor(0xFF10233F);
        settings.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showSettings(); } });
        row.addView(paste); row.addView(analyze); row.addView(settings);
        inputCard.addView(row);
        statusTv = tv("", 13, sub, false);
        inputCard.addView(statusTv);
        root.addView(inputCard);

        resultBox = cardBox(); resultBox.setVisibility(View.GONE);
        root.addView(resultBox);

        root.addView(tv(I18n.t("queue"), 17, fg, true));
        queueBox = new LinearLayout(this); queueBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(queueBox);

        LinearLayout histHead = new LinearLayout(this);
        histHead.addView(tv(I18n.t("history"), 17, fg, true));
        Button clear = btn(I18n.t("clear_history"), 0xFF8E2434);
        clear.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            Engine.clearHistory(MainActivity.this); refreshHistory(); } });
        histHead.addView(clear);
        root.addView(histHead);
        historyBox = new LinearLayout(this); historyBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(historyBox);

        setContentView(scroll);
        refreshQueue(); refreshHistory();
    }

    // ---------- language / settings ----------
    private void showLanguageChooser(final boolean first) {
        new AlertDialog.Builder(this).setTitle(I18n.t("choose_lang"))
            .setItems(I18n.LANG_NAMES, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    I18n.set(MainActivity.this, I18n.LANGS[which]);
                    buildUi();
                }
            }).setCancelable(!first).show();
    }
    private void showSettings() {
        String[] items = { I18n.t("language") + ": " + I18n.LANG_NAMES[java.util.Arrays.asList(I18n.LANGS).indexOf(I18n.lang())],
                I18n.t("theme") + ": " + (dark ? "✓" : "—"),
                I18n.t("update_engine") };
        new AlertDialog.Builder(this).setTitle(I18n.t("settings"))
            .setItems(items, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    if (which == 0) showLanguageChooser(false);
                    else if (which == 2) {
                        toast(I18n.t("updating"));
                        Engine.maybeUpdate(MainActivity.this, true, new Runnable() { public void run() {
                            runOnUiThread(new Runnable() { public void run() { toast(I18n.t("updated")); } });
                        } });
                    } else {
                        dark = !dark;
                        prefs().edit().putBoolean("dark", dark).apply();
                        buildUi();
                    }
                }
            }).setNegativeButton(I18n.t("close"), null).show();
    }

    // ---------- analyze (fast: one flat extraction, cached) ----------
    private void analyze() {
        final String url = extractUrl(urlBox.getText().toString().trim());
        if (url == null) { toast(I18n.t("bad_url")); return; }
        currentUrl = Engine.normalizeUrl(url);
        final long t0 = System.currentTimeMillis();
        JSONObject hit = Fast.cached(currentUrl);
        if (hit == null) hit = Engine.cached(currentUrl);
        if (hit != null && (hit.optJSONArray("formats") != null || hit.optJSONArray("entries") != null)) {
            info = hit; statusTv.setText("⚡ 0.0s"); showResult(); return;
        }
        analyzing = true;
        // INSTANT card (<300ms): platform + Best + formats + Download enabled immediately,
        // metadata/qualities fill in async in PARALLEL. User never waits.
        statusTv.setText(I18n.t("analyzing") + "  •  " + Engine.platform(url));
        info = new JSONObject();
        try { info.put("title", Engine.platform(url)); } catch (Throwable ignored) { }
        showResult();
        final boolean playlist = Fast.isPlaylist(currentUrl);
        final int gen = ++analyzeGen;
        final java.util.concurrent.atomic.AtomicBoolean done =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean titled =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        // metadata racers: oEmbed vs OpenGraph scrape (FB/IG) — first title wins
        if (!playlist) {
            for (int r = 0; r < 2; r++) {
                final boolean og = r == 1;
                new Thread(new Runnable() { public void run() {
                    JSONObject meta = og ? Fast.ogMeta(currentUrl) : Fast.oembed(currentUrl);
                    if (meta == null || meta.optString("title").isEmpty()) return;
                    if (done.get() || !titled.compareAndSet(false, true)) return;
                    final JSONObject m = meta;
                    runOnUiThread(new Runnable() { public void run() {
                        if (gen != analyzeGen || done.get()) return;
                        if (info == null || info.optJSONArray("formats") == null) { info = m; showResult(); }
                        statusTv.setText("⚡ " + String.format("%.1fs", (System.currentTimeMillis() - t0) / 1000.0)
                                + "  •  " + I18n.t("loading_qualities"));
                    } });
                } }).start();
            }
        }
        new Thread(new Runnable() { public void run() {
            // YouTube: InnerTube full formats (races oEmbed above for title)
            if (!playlist && Fast.youtubeId(currentUrl) != null) {
                final JSONObject fast = Fast.youtube(currentUrl);
                if (fast != null) {
                    if (!done.compareAndSet(false, true)) return;
                    runOnUiThread(new Runnable() { public void run() {
                        if (gen != analyzeGen) return;
                        analyzing = false; info = fast;
                        statusTv.setText("⚡ " + String.format("%.1fs", (System.currentTimeMillis() - t0) / 1000.0));
                        showResult();
                    } });
                    return;
                }
            }
            // yt-dlp in parallel with metadata racers (qualities / playlist / fallback)
            try {
                final JSONObject j = Engine.analyze(MainActivity.this, currentUrl);
                if (!done.compareAndSet(false, true)) return;
                Fast.putCache(currentUrl, j);
                runOnUiThread(new Runnable() { public void run() {
                    if (gen != analyzeGen) return;
                    analyzing = false; info = j;
                    statusTv.setText("⚡ " + String.format("%.1fs", (System.currentTimeMillis() - t0) / 1000.0));
                    showResult();
                } });
            } catch (Throwable e) {
                if (!done.compareAndSet(false, true)) return;
                final String msg = String.valueOf(e.getMessage());
                runOnUiThread(new Runnable() { public void run() {
                    if (gen != analyzeGen) return;
                    analyzing = false;
                    statusTv.setText(DownloadService.friendly(msg));
                } });
            }
        } }).start();
    }

    private void loadThumb(final ImageView iv, final String thumbUrl) {
        if (thumbUrl == null || thumbUrl.isEmpty()) return;
        new Thread(new Runnable() { public void run() {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(thumbUrl).openConnection();
                c.setConnectTimeout(5000); c.setReadTimeout(5000);
                InputStream in = c.getInputStream();
                final Bitmap bmp = BitmapFactory.decodeStream(in); in.close();
                if (bmp != null) runOnUiThread(new Runnable() { public void run() { iv.setImageBitmap(bmp); } });
            } catch (Throwable ignored) { }
        } }).start();
    }
    private String fmtDur(double d) {
        int s = (int) d; return String.format("%d:%02d", s / 60, s % 60);
    }
    private String entryUrl(JSONObject e) {
        String u = e.optString("webpage_url");
        if (u.startsWith("http")) return u;
        u = e.optString("url");
        if (u.startsWith("http")) return u;
        String id = e.optString("id");
        if (!id.isEmpty()) {
            String key = (e.optString("ie_key") + e.optString("extractor_key")).toLowerCase();
            if (key.contains("youtube")) return "https://www.youtube.com/watch?v=" + id;
        }
        return "";
    }

    private void showResult() {
        resultBox.removeAllViews(); resultBox.setVisibility(View.VISIBLE);
        JSONArray entries = info.optJSONArray("entries");
        // flatten one level (some pages nest entries)
        List<JSONObject> flat = new ArrayList<JSONObject>();
        if (entries != null) for (int i = 0; i < entries.length(); i++) {
            JSONObject e = entries.optJSONObject(i);
            if (e == null) continue;
            JSONArray sub = e.optJSONArray("entries");
            if (sub != null && sub.length() > 0 && e.optString("title").isEmpty())
                for (int k = 0; k < sub.length(); k++) { JSONObject x = sub.optJSONObject(k); if (x != null) flat.add(x); }
            else flat.add(e);
        }
        if (flat.size() > 1) { showPlaylist(flat); return; }
        if (flat.size() == 1 && info.optJSONArray("formats") == null) {
            // single entry wrapper: analyze the entry itself (cached/fast path)
            String u = entryUrl(flat.get(0));
            if (!u.isEmpty() && !u.equals(currentUrl)) { urlBox.setText(u); analyze(); return; }
        }
        if (analyzing && info.optJSONArray("formats") == null) {
            ProgressBar shimmer = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            shimmer.setIndeterminate(true);
            resultBox.addView(shimmer);
        }
        final ImageView thumb = new ImageView(this);
        thumb.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200)));
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        resultBox.addView(thumb);
        loadThumb(thumb, info.optString("thumbnail"));
        resultBox.addView(tv(info.optString("title"), 16, fg, true));
        resultBox.addView(tv(I18n.t("platform") + ": " + Engine.platform(currentUrl)
                + "   •   " + I18n.t("duration") + ": " + fmtDur(info.optDouble("duration")), 13, sub, false));
        // real qualities from formats (label = short side, value = height cap)
        java.util.TreeMap<Integer, Integer> heights =
                new java.util.TreeMap<Integer, Integer>(Collections.reverseOrder());
        JSONArray fmts = info.optJSONArray("formats");
        if (fmts != null) for (int i = 0; i < fmts.length(); i++) {
            JSONObject f = fmts.optJSONObject(i); if (f == null) continue;
            int h = f.optInt("height"), w = f.optInt("width");
            String vc = f.optString("vcodec");
            if (h > 0 && !vc.isEmpty() && !"none".equals(vc)) {
                int label = w > 0 ? Math.min(w, h) : h;
                Integer cur = heights.get(label);
                if (cur == null || h > cur) heights.put(label, h);
            }
        }
        addQualityFormatRows(heights);
        Button dl = btn("⬇ " + I18n.t("download"), 0xFF1B7A43);
        dl.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
        dl.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            int h = Engine.isAudio(selFmt) ? 0 : selHeight;
            DownloadService.enqueue(MainActivity.this, currentUrl,
                    info.optString("title", "video"), selFmt, h,
                    Fast.pickDirect(info, selFmt, h));
            toast(I18n.t("downloading"));
        } });
        resultBox.addView(dl);
        markQuality();
    }

    private void addQualityFormatRows(java.util.TreeMap<Integer, Integer> heights) {
        resultBox.addView(tv(I18n.t("quality"), 14, fg, true));
        LinearLayout qRow = new LinearLayout(this);
        qRow.setOrientation(LinearLayout.HORIZONTAL);
        qualityBtns.clear(); qualityVals.clear();
        addQualityBtn(qRow, I18n.t("best"), 0);
        for (java.util.Map.Entry<Integer, Integer> e : heights.entrySet())
            addQualityBtn(qRow, e.getKey() + "p", e.getValue());
        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(this);
        hsv.addView(qRow); resultBox.addView(hsv);
        resultBox.addView(tv(I18n.t("format"), 14, fg, true));
        LinearLayout fRow = new LinearLayout(this);
        fRow.setOrientation(LinearLayout.HORIZONTAL);
        formatBtns.clear();
        for (final String fmt : Engine.FORMATS) {
            final Button fb = btn(fmt.toUpperCase(), 0xFF455A75);
            formatBtns.add(fb);
            fb.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                selFmt = fmt; markFormat(); } });
            fRow.addView(fb);
        }
        android.widget.HorizontalScrollView fhsv = new android.widget.HorizontalScrollView(this);
        fhsv.addView(fRow); resultBox.addView(fhsv);
        markFormat();
    }

    // ---- multi-video page/playlist: user picks which videos to download ----
    private void showPlaylist(List<JSONObject> flat) {
        String title = info.optString("title");
        if (!title.isEmpty()) resultBox.addView(tv(title, 16, fg, true));
        resultBox.addView(tv(flat.size() + " " + I18n.t("videos_found")
                + "  •  " + Engine.platform(currentUrl), 14, sub, false));
        LinearLayout selRow = new LinearLayout(this);
        Button all = btn(I18n.t("select_all"), accent);
        Button none = btn(I18n.t("select_none"), 0xFF455A75);
        selRow.addView(all); selRow.addView(none);
        resultBox.addView(selRow);
        entryChecks.clear(); entryData.clear();
        int shown = Math.min(flat.size(), 100);
        for (int i = 0; i < shown; i++) {
            JSONObject e = flat.get(i);
            final String u = entryUrl(e);
            String t = e.optString("title");
            if (t.isEmpty()) t = "video " + (i + 1);
            LinearLayout rowL = new LinearLayout(this);
            rowL.setOrientation(LinearLayout.HORIZONTAL);
            rowL.setGravity(Gravity.CENTER_VERTICAL);
            rowL.setPadding(0, dp(4), 0, dp(4));
            CheckBox cb = new CheckBox(this);
            cb.setChecked(i == 0);
            cb.setEnabled(!u.isEmpty());
            entryChecks.add(cb); entryData.add(new String[]{u, t});
            rowL.addView(cb);
            String th = e.optString("thumbnail");
            if (th.isEmpty()) {
                JSONArray ths = e.optJSONArray("thumbnails");
                if (ths != null && ths.length() > 0) th = ths.optJSONObject(0) == null ? "" : ths.optJSONObject(0).optString("url");
            }
            if (!th.isEmpty()) {
                ImageView iv = new ImageView(this);
                iv.setLayoutParams(new LinearLayout.LayoutParams(dp(84), dp(48)));
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                rowL.addView(iv); loadThumb(iv, th);
            }
            LinearLayout txt = new LinearLayout(this);
            txt.setOrientation(LinearLayout.VERTICAL);
            txt.setPadding(dp(8), 0, dp(8), 0);
            TextView tt = tv(t, 14, fg, false); tt.setMaxLines(2);
            txt.addView(tt);
            double d = e.optDouble("duration");
            if (d > 0) txt.addView(tv(fmtDur(d), 12, sub, false));
            rowL.addView(txt);
            final CheckBox fcb = cb;
            rowL.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                if (fcb.isEnabled()) fcb.setChecked(!fcb.isChecked()); } });
            resultBox.addView(rowL);
        }
        all.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            for (CheckBox c : entryChecks) if (c.isEnabled()) c.setChecked(true); } });
        none.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            for (CheckBox c : entryChecks) c.setChecked(false); } });
        // generic quality caps (flat entries carry no formats; cap applied per video at download)
        java.util.TreeMap<Integer, Integer> caps =
                new java.util.TreeMap<Integer, Integer>(Collections.reverseOrder());
        for (int q : new int[]{2160, 1440, 1080, 720, 480, 360}) caps.put(q, q);
        addQualityFormatRows(caps);
        Button dl = btn("⬇ " + I18n.t("download_selected"), 0xFF1B7A43);
        dl.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
        dl.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            int n = 0;
            for (int i = 0; i < entryChecks.size(); i++)
                if (entryChecks.get(i).isChecked() && !entryData.get(i)[0].isEmpty()) {
                    DownloadService.enqueue(MainActivity.this, entryData.get(i)[0],
                            entryData.get(i)[1], selFmt, Engine.isAudio(selFmt) ? 0 : selHeight);
                    n++;
                }
            toast(n == 0 ? I18n.t("select_one") : I18n.t("queued") + " (" + n + ")");
        } });
        resultBox.addView(dl);
        markQuality();
    }
    private void addQualityBtn(LinearLayout row, String label, final int h) {
        Button b = btn(label, 0xFF455A75);
        qualityBtns.add(b); qualityVals.add(h);
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            selHeight = h; markQuality(); } });
        row.addView(b);
    }
    private void markFormat() {
        for (int i = 0; i < formatBtns.size(); i++)
            formatBtns.get(i).setBackground(round(Engine.FORMATS[i].equals(selFmt) ? accent : 0xFF455A75, 12));
    }
    private void markQuality() {
        for (int i = 0; i < qualityBtns.size(); i++)
            qualityBtns.get(i).setBackground(round(qualityVals.get(i) == selHeight ? accent : 0xFF455A75, 12));
    }

    // ---------- queue & history ----------
    private void refreshQueue() {
        if (queueBox == null) return;
        queueBox.removeAllViews();
        List<DownloadService.Task> tasks;
        synchronized (DownloadService.TASKS) { tasks = new ArrayList<DownloadService.Task>(DownloadService.TASKS); }
        if (tasks.isEmpty()) { queueBox.addView(tv(I18n.t("empty_queue"), 13, sub, false)); return; }
        for (final DownloadService.Task t : tasks) {
            LinearLayout c = cardBox();
            c.addView(tv(t.title, 14, fg, true));
            String st = I18n.t(t.status);
            if ("failed".equals(t.status) && !t.error.isEmpty()) st += " — " + t.error;
            c.addView(tv(st + "  •  " + t.fmt.toUpperCase() + (!t.mp3 && t.height > 0 ? " " + t.height + "p" : "") + (t.error.isEmpty() || !"done".equals(t.status) ? "" : " — " + t.error), 12, sub, false));
            ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            pb.setMax(100); pb.setProgress((int) t.progress);
            c.addView(pb);
            c.addView(tv(String.format("%.1f%%", t.progress), 12, sub, false));
            LinearLayout row = new LinearLayout(this);
            if ("downloading".equals(t.status) || "waiting".equals(t.status)) {
                Button p = btn(I18n.t("pause"), gold); p.setTextColor(0xFF10233F);
                p.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                    DownloadService.pauseTask(t); refreshQueue(); } });
                Button x = btn(I18n.t("cancel"), 0xFF8E2434);
                x.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                    DownloadService.cancelTask(t); refreshQueue(); } });
                row.addView(p); row.addView(x);
            } else if ("paused".equals(t.status) || "failed".equals(t.status)) {
                Button r = btn(I18n.t("resume"), accent);
                r.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                    DownloadService.resumeTask(MainActivity.this, t); refreshQueue(); } });
                row.addView(r);
            } else if ("done".equals(t.status)) {
                Button o = btn(I18n.t("open"), 0xFF1B7A43);
                o.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openUri(t.uri, t.fmt); } });
                row.addView(o);
            }
            c.addView(row);
            queueBox.addView(c);
        }
    }
    private void refreshHistory() {
        if (historyBox == null) return;
        historyBox.removeAllViews();
        List<String[]> h = Engine.history(this);
        if (h.isEmpty()) { historyBox.addView(tv(I18n.t("empty_history"), 13, sub, false)); return; }
        for (final String[] e : h) {
            if (e.length < 3) continue;
            LinearLayout c = cardBox();
            c.addView(tv(e[0], 14, fg, true));
            c.addView(tv(e[2].toUpperCase() + "  •  " + I18n.t("saved"), 12, sub, false));
            Button o = btn(I18n.t("open"), accent);
            final String fmt = e[2];
            o.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openUri(e[1], fmt); } });
            c.addView(o);
            historyBox.addView(c);
        }
    }
    private void openUri(String uri, String fmt) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse(uri), Engine.mime(fmt));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Throwable e) { toast(I18n.t("failed")); }
    }
}

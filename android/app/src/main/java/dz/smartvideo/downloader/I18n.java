package dz.smartvideo.downloader;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashMap;
import java.util.Map;

/** Independent translation tables (ar/fr/en). Add a language = add a map. */
public final class I18n {
    public static final String[] LANGS = {"ar", "fr", "en"};
    public static final String[] LANG_NAMES = {"العربية", "Français", "English"};
    private static String lang = "ar";
    private static final Map<String, Map<String, String>> T = new HashMap<String, Map<String, String>>();

    private static void put(String k, String ar, String fr, String en) {
        Map<String, String> m = new HashMap<String, String>();
        m.put("ar", ar); m.put("fr", fr); m.put("en", en); T.put(k, m);
    }
    static {
        put("app", "Smart Video Downloader Pro", "Smart Video Downloader Pro", "Smart Video Downloader Pro");
        put("dev", "المطور: الأستاذ إبراهيم الخليل", "Développeur : الأستاذ إبراهيم الخليل", "Developer: الأستاذ إبراهيم الخليل");
        put("hint", "الصق رابط الفيديو هنا…", "Collez le lien de la vidéo ici…", "Paste the video link here…");
        put("paste", "لصق", "Coller", "Paste");
        put("analyze", "تحليل الرابط", "Analyser", "Analyze");
        put("analyzing", "جارٍ تحليل الرابط…", "Analyse du lien…", "Analyzing link…");
        put("download", "تحميل", "Télécharger", "Download");
        put("quality", "الجودة", "Qualité", "Quality");
        put("best", "الأفضل", "Meilleure", "Best");
        put("format", "الصيغة", "Format", "Format");
        put("queue", "قائمة التحميل", "File de téléchargement", "Download queue");
        put("history", "سجل التحميلات", "Historique", "History");
        put("settings", "الإعدادات", "Paramètres", "Settings");
        put("language", "اللغة", "Langue", "Language");
        put("theme", "الوضع الليلي", "Mode sombre", "Dark mode");
        put("choose_lang", "اختر لغة البرنامج", "Choisissez la langue", "Choose app language");
        put("duration", "المدة", "Durée", "Duration");
        put("platform", "المنصة", "Plateforme", "Platform");
        put("waiting", "في الانتظار", "En attente", "Waiting");
        put("downloading", "جارٍ التحميل", "Téléchargement", "Downloading");
        put("merging", "جارٍ دمج الصوت والصورة…", "Fusion audio/vidéo…", "Merging audio and video…");
        put("done", "اكتمل التحميل", "Téléchargement terminé", "Download complete");
        put("failed", "فشل التحميل", "Échec du téléchargement", "Download failed");
        put("paused", "متوقف مؤقتًا", "En pause", "Paused");
        put("pause", "إيقاف مؤقت", "Pause", "Pause");
        put("resume", "استئناف", "Reprendre", "Resume");
        put("cancel", "إلغاء", "Annuler", "Cancel");
        put("open", "فتح", "Ouvrir", "Open");
        put("bad_url", "رابط غير صالح", "Lien invalide", "Invalid link");
        put("analyze_fail", "تعذّر تحليل الرابط. تحقق من الرابط والاتصال.", "Analyse impossible. Vérifiez le lien et la connexion.", "Could not analyze the link. Check the link and connection.");
        put("no_video", "الملف الناتج لا يحتوي على مسار فيديو صالح", "Le fichier ne contient pas de piste vidéo valide", "Result file has no valid video track");
        put("saved", "حُفظ في مجلد التنزيلات", "Enregistré dans Téléchargements", "Saved to Downloads");
        put("empty_history", "لا توجد تحميلات سابقة", "Aucun téléchargement", "No downloads yet");
        put("empty_queue", "لا توجد تحميلات جارية", "Aucun téléchargement en cours", "No active downloads");
        put("init_engine", "جارٍ تجهيز محرك التحميل…", "Préparation du moteur…", "Preparing download engine…");
        put("engine_fail", "تعذّر تجهيز محرك التحميل", "Échec de préparation du moteur", "Could not prepare download engine");
        put("clear_history", "مسح السجل", "Effacer l'historique", "Clear history");
        put("close", "إغلاق", "Fermer", "Close");
        put("version", "الإصدار 2.4.1", "Version 2.4.1", "Version 2.4.1");
        put("update_engine", "تحديث محرك التحميل", "Mettre à jour le moteur", "Update download engine");
        put("updating", "جارٍ تحديث المحرك…", "Mise à jour du moteur…", "Updating engine…");
        put("updated", "المحرك محدّث", "Moteur à jour", "Engine updated");
        put("login_required", "هذا المحتوى يتطلب تسجيل الدخول في الموقع الأصلي ولا يمكن تحميله", "Ce contenu exige une connexion sur le site d'origine", "This content requires login on the original site");
        put("unsupported", "هذا الموقع أو الرابط غير مدعوم حاليًا، جرّب تحديث المحرك من الإعدادات", "Site ou lien non pris en charge, mettez à jour le moteur", "This site/link is not supported yet; try updating the engine");
        put("drm", "المحتوى محمي بنظام DRM", "Contenu protégé par DRM", "DRM-protected content");
        put("videos_found", "فيديو — اختر ما تريد تحميله", "vidéos — choisissez à télécharger", "videos — choose what to download");
        put("select_all", "تحديد الكل", "Tout sélectionner", "Select all");
        put("select_none", "إلغاء التحديد", "Tout désélectionner", "Select none");
        put("download_selected", "تحميل المحدد", "Télécharger la sélection", "Download selected");
        put("select_one", "اختر فيديو واحدًا على الأقل", "Choisissez au moins une vidéo", "Select at least one video");
        put("queued", "أُضيف إلى قائمة التحميل", "Ajouté à la file", "Added to download queue");
        put("loading_qualities", "جارٍ جلب الجودات…", "Chargement des qualités…", "Loading qualities…");
        put("download_403", "رفض الموقع التحميل مؤقتًا (403). أعد المحاولة بعد قليل أو حدّث المحرك من الإعدادات", "Le site a refusé le téléchargement (403). Réessayez ou mettez à jour le moteur", "The site refused the download (403). Retry shortly or update the engine");
        put("download_fail", "تعذّر إتمام التحميل. تحقق من الاتصال وحاول مجددًا", "Téléchargement impossible. Vérifiez la connexion et réessayez", "Download could not be completed. Check connection and retry");
        put("saved_in_app", "حُفظ داخل التطبيق (تعذّر النشر في التنزيلات)", "Enregistré dans l'app", "Saved inside the app");
    }
    public static void load(Context c) {
        SharedPreferences p = c.getSharedPreferences("svd", Context.MODE_PRIVATE);
        lang = p.getString("lang", null);
    }
    public static boolean hasLang() { return lang != null; }
    public static String lang() { return lang == null ? "ar" : lang; }
    public static boolean isRtl() { return "ar".equals(lang()); }
    public static void set(Context c, String l) {
        lang = l;
        c.getSharedPreferences("svd", Context.MODE_PRIVATE).edit().putString("lang", l).apply();
    }
    public static String t(String k) {
        Map<String, String> m = T.get(k);
        if (m == null) return k;
        String v = m.get(lang());
        return v == null ? m.get("en") : v;
    }
}

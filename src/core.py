# -*- coding: utf-8 -*-
"""Smart Video Downloader Pro V2.4.1 - core engine (no GUI dependencies).

Uses yt-dlp as download engine and FFmpeg for merging/conversion.
No API keys, no DRM circumvention, no telemetry.

V2.0 root-cause fix for "MP4 has sound but no picture":
  * The old selector used bv* (which may pick a combined format) and fell
    back to b/best, which on many sites is an audio-only format; and when
    FFmpeg was missing from the EXE the merge silently never happened,
    leaving an audio file renamed to .mp4. Nothing verified the result.
  * Now video formats always require a real video stream
    (bestvideo + bestaudio with known-none streams excluded, H.264+AAC preferred
    for MP4) with no audio-only fallback, FFmpeg/FFprobe must be present,
    unmerged .fNNN parts are merged manually, MP4 is normalised to
    H.264+AAC, and ffprobe must confirm video+audio streams before a
    download is reported as successful.
"""
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.request
import urllib.parse
import gzip
import threading
from dataclasses import dataclass, field, asdict
from pathlib import Path
from urllib.parse import urlparse

APP_NAME = "Smart Video Downloader Pro"
APP_VERSION = "2.4.1"
DEVELOPER = "الأستاذ إبراهيم الخليل"

LANGUAGES = {"ar": "العربية", "fr": "Français", "en": "English"}
DEFAULT_LANGUAGE = "ar"
RTL_LANGUAGES = {"ar"}

PLATFORMS = [
    ("youtube", "YouTube", ("youtube.com", "youtu.be", "youtube-nocookie.com")),
    ("facebook", "Facebook", ("facebook.com", "fb.watch", "fb.com")),
    ("instagram", "Instagram", ("instagram.com",)),
    ("tiktok", "TikTok", ("tiktok.com",)),
    ("x", "X (Twitter)", ("x.com", "twitter.com")),
    ("vimeo", "Vimeo", ("vimeo.com",)),
    ("dailymotion", "Dailymotion", ("dailymotion.com", "dai.ly")),
    ("twitch", "Twitch", ("twitch.tv",)),
    ("soundcloud", "SoundCloud", ("soundcloud.com",)),
    ("reddit", "Reddit", ("reddit.com",)),
    ("telegram", "Telegram", ("t.me", "telegram.org")),
]


def detect_platform(url, lang=None):
    """Return (key, display name) for known platforms, else generic."""
    try:
        host = (urlparse(url.strip()).hostname or "").lower()
    except Exception:
        host = ""
    for key, name, domains in PLATFORMS:
        if any(host == d or host.endswith("." + d) for d in domains):
            return key, name
    return "generic", tr("platform_generic", lang)


def is_valid_url(url):
    try:
        p = urlparse(url.strip())
        return p.scheme in ("http", "https") and bool(p.netloc)
    except Exception:
        return False


def app_data_dir():
    if sys.platform.startswith("win"):
        base = os.environ.get("APPDATA") or str(Path.home())
    elif sys.platform == "darwin":
        base = str(Path.home() / "Library" / "Application Support")
    else:
        base = os.environ.get("XDG_CONFIG_HOME") or str(Path.home() / ".config")
    d = Path(base) / "SmartVideoDownloader"
    d.mkdir(parents=True, exist_ok=True)
    return d


def resource_path(*parts):
    """Path inside PyInstaller bundle or next to the sources."""
    base = getattr(sys, "_MEIPASS", None)
    if base:
        return Path(base).joinpath(*parts)
    return Path(__file__).resolve().parent.parent.joinpath(*parts)


# --------------------------------------------------------------------- i18n
_TRANSLATIONS = {}


def _translation_file(lang):
    for cand in (Path(__file__).resolve().parent / "i18n" / f"{lang}.json",
                 resource_path("i18n", f"{lang}.json"),
                 resource_path("src", "i18n", f"{lang}.json")):
        if cand.is_file():
            return cand
    return None


def load_translations(lang):
    if lang not in LANGUAGES:
        lang = DEFAULT_LANGUAGE
    if lang not in _TRANSLATIONS:
        data = {}
        f = _translation_file(lang)
        if f:
            try:
                data = json.loads(f.read_text(encoding="utf-8"))
            except Exception:
                data = {}
        _TRANSLATIONS[lang] = data
    return _TRANSLATIONS[lang]


def saved_language():
    """Language explicitly saved in settings.json, or None (first run)."""
    try:
        data = json.loads((app_data_dir() / "settings.json").read_text(
            encoding="utf-8"))
        lang = data.get("language")
        return lang if lang in LANGUAGES else None
    except Exception:
        return None


def current_language():
    return saved_language() or DEFAULT_LANGUAGE


def tr(key, lang=None, **kwargs):
    """Translate key; falls back to Arabic, then to the key itself."""
    lang = lang if lang in LANGUAGES else current_language()
    text = load_translations(lang).get(key)
    if text is None and lang != DEFAULT_LANGUAGE:
        text = load_translations(DEFAULT_LANGUAGE).get(key)
    if text is None:
        text = key
    if kwargs:
        try:
            text = text.format(**kwargs)
        except Exception:
            pass
    return text


# ------------------------------------------------------------------- ffmpeg
def _exe_name(name):
    return name + ".exe" if sys.platform.startswith("win") else name


def find_ffmpeg():
    """Directory containing BOTH ffmpeg and ffprobe, or None.

    Searches the PyInstaller bundle, next to the executable, the source
    tree, the app-data bin folder (updater), then the system PATH.
    """
    ffmpeg, ffprobe = _exe_name("ffmpeg"), _exe_name("ffprobe")
    exe_dir = Path(sys.executable).resolve().parent
    candidates = [
        resource_path("bin"), resource_path("."),
        exe_dir / "bin", exe_dir,
        Path.cwd() / "bin",
        app_data_dir() / "bin",
    ]
    for cand in candidates:
        try:
            if (cand / ffmpeg).is_file() and (cand / ffprobe).is_file():
                return str(cand)
        except Exception:
            continue
    found, found_probe = shutil.which("ffmpeg"), shutil.which("ffprobe")
    if found and found_probe:
        return str(Path(found).parent)
    return None


def ffmpeg_paths():
    """(ffmpeg, ffprobe) absolute paths, or (None, None)."""
    d = find_ffmpeg()
    if not d:
        return None, None
    return str(Path(d) / _exe_name("ffmpeg")), str(Path(d) / _exe_name("ffprobe"))


def external_ytdlp():
    """Standalone yt-dlp binary downloaded by the in-app updater, if any."""
    p = app_data_dir() / "bin" / _exe_name("yt-dlp")
    return str(p) if p.is_file() else None


def human_size(n):
    if not n:
        return "—"
    for unit in ("B", "KB", "MB", "GB"):
        if n < 1024:
            return f"{n:.1f} {unit}"
        n /= 1024.0
    return f"{n:.1f} TB"


def human_speed(n, lang=None):
    return human_size(n) + tr("per_second", lang) if n else "—"


def human_eta(sec):
    if sec is None:
        return "—"
    sec = int(sec)
    h, rem = divmod(sec, 3600)
    m, s = divmod(rem, 60)
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m:02d}:{s:02d}"


def human_duration(sec):
    if not sec:
        return "—"
    return human_eta(sec)


# ------------------------------------------------------------------- errors
ERROR_MAP = [
    (r"private video|this video is private", "err_private"),
    (r"sign in to confirm your age|age.restricted", "err_age"),
    (r"login required|log in|authentication", "err_login"),
    (r"drm|protected", "err_drm"),
    (r"video unavailable|not available|removed", "err_unavailable"),
    (r"unsupported url", "err_unsupported"),
    (r"unable to extract|no video formats|requested format is not available",
     "err_extract"),
    (r"timed out|timeout|connection|network|getaddrinfo|temporary failure",
     "err_network"),
    (r"403|forbidden", "err_403"),
    (r"404|not found", "err_404"),
    (r"429|too many requests|rate.limit", "err_429"),
    (r"ffmpeg|ffprobe", "err_ffmpeg"),
    (r"no space|disk full", "err_no_space"),
    (r"permission", "err_permission"),
]


def friendly_error(exc, lang=None):
    msg = str(exc)
    low = msg.lower()
    for pattern, key in ERROR_MAP:
        if re.search(pattern, low):
            return tr(key, lang)
    msg = re.sub(r"^ERROR:\s*", "", msg).strip()
    return tr("err_generic", lang,
              msg=msg[:300] if msg else tr("err_unknown", lang))


@dataclass
class MediaInfo:
    url: str
    title: str = ""
    duration: float = 0
    thumbnail: str = ""
    uploader: str = ""
    platform: str = ""
    heights: list = field(default_factory=list)   # available video heights
    is_playlist: bool = False
    entries: list = field(default_factory=list)   # [{url,title,duration}]
    webpage_url: str = ""
    formats: list = field(default_factory=list)  # direct stream formats (fast path)
    source: str = ""        # fast / oembed / yt-dlp / cache
    fetched_in: float = 0.0


def _base_opts():
    opts = {
        "quiet": True,
        "no_warnings": True,
        "socket_timeout": 15,
        "retries": 3,
        "fragment_retries": 10,
        "concurrent_fragment_downloads": 8,
        "http_chunk_size": 1048576,
        "windowsfilenames": True,
        "restrictfilenames": False,
    }
    ff = find_ffmpeg()
    if ff:
        opts["ffmpeg_location"] = ff
    return opts


# ------------------------------------------------------------- fast fetch --
# V2.4.1: paste -> result in ~5s. Native HTTP analysis (no yt-dlp process
# start) for common platforms; yt-dlp remains fallback/background.
STREAM_UA = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L) gzip"
_BROWSER_UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
               "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")
_CACHE = {}
_CACHE_LOCK = threading.Lock()
_CACHE_TTL = 6 * 3600       # metadata
_STREAM_TTL = 30 * 60       # direct stream URLs expire / 403 when stale

def _http(url, data=None, ua=None, timeout=6, headers=None):
    h = {"User-Agent": ua or _BROWSER_UA, "Accept-Encoding": "gzip",
         "Accept-Language": "en-US,en;q=0.9", "Connection": "keep-alive"}
    if headers: h.update(headers)
    req = urllib.request.Request(url, data=data, headers=h)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        raw = r.read()
        if r.headers.get("Content-Encoding") == "gzip":
            raw = gzip.decompress(raw)
        return raw

def _http_json(url, data=None, ua=None, timeout=6):
    if data is not None:
        return json.loads(_http(url, json.dumps(data).encode(), ua, timeout,
                                {"Content-Type": "application/json"}))
    return json.loads(_http(url, None, ua, timeout))

def _cache_file():
    return app_data_dir() / "analysis-cache.json"

def _cache_get(url):
    now = time.time()
    with _CACHE_LOCK:
        hit = _CACHE.get(url)
    if hit is None:
        try:
            disk = json.loads(_cache_file().read_text(encoding="utf-8"))
            hit = disk.get(url)
            if hit:
                with _CACHE_LOCK: _CACHE[url] = hit
        except Exception:
            hit = None
    if not hit or now - hit.get("ts", 0) > _CACHE_TTL:
        return None
    info = MediaInfo(**{k: v for k, v in hit["info"].items()
                        if k in MediaInfo.__dataclass_fields__})
    if now - hit["ts"] > _STREAM_TTL:
        for f in info.formats: f.pop("url", None)
    info.source = "cache"
    return info

def _cache_put(url, info):
    entry = {"ts": time.time(), "info": asdict(info)}
    with _CACHE_LOCK:
        _CACHE[url] = entry
        while len(_CACHE) > 50: _CACHE.pop(next(iter(_CACHE)))
        snapshot = dict(_CACHE)
    def save():
        try: _cache_file().write_text(json.dumps(snapshot, ensure_ascii=False), encoding="utf-8")
        except Exception: pass
    threading.Thread(target=save, daemon=True).start()

def youtube_id(url):
    m = re.search(r"(?:v=|youtu\.be/|shorts/|live/|embed/)([A-Za-z0-9_-]{11})", url or "")
    return m.group(1) if m else None

def _parse_innertube(d, vid):
    vd = d.get("videoDetails") or {}
    sd = d.get("streamingData") or {}
    fmts = []
    for f in (sd.get("formats") or []) + (sd.get("adaptiveFormats") or []):
        if not f.get("url"): continue
        mime = f.get("mimeType") or ""
        codecs = re.search(r'codecs="([^"]+)"', mime)
        cl = codecs.group(1).split(",") if codecs else []
        fmts.append({"itag": f.get("itag"), "url": f["url"],
                     "height": f.get("height") or 0, "width": f.get("width") or 0,
                     "vcodec": cl[0].strip() if cl and not mime.startswith("audio") else "none",
                     "acodec": (cl[1].strip() if len(cl) > 1 else
                                cl[0].strip() if mime.startswith("audio") and cl else "none"),
                     "ext": mime.split(";")[0].split("/")[-1],
                     "tbr": (f.get("bitrate") or 0) // 1000,
                     "filesize": int(f.get("contentLength") or 0)})
    if not vd.get("title") or not fmts: return None
    thumbs = (vd.get("thumbnail") or {}).get("thumbnails") or []
    heights = sorted({f["height"] for f in fmts if f["height"] and f["vcodec"] != "none"}, reverse=True)
    return MediaInfo(url=f"https://www.youtube.com/watch?v={vid}", title=vd["title"],
                     duration=float(vd.get("lengthSeconds") or 0),
                     thumbnail=thumbs[-1]["url"] if thumbs else "",
                     uploader=vd.get("author") or "", platform="YouTube",
                     heights=heights, formats=fmts, source="fast",
                     webpage_url=f"https://www.youtube.com/watch?v={vid}")

def _fast_youtube(url):
    vid = youtube_id(url)
    if not vid: return None
    body = {"context": {"client": {"clientName": "ANDROID_VR", "clientVersion": "1.60.19",
            "hl": "en", "gl": "US", "deviceMake": "Oculus", "deviceModel": "Quest 3",
            "androidSdkVersion": 32}},
            "videoId": vid, "contentCheckOk": True, "racyCheckOk": True}
    d = _http_json("https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
                   body, STREAM_UA, timeout=6)
    info = _parse_innertube(d, vid)
    if info: info.url = url
    return info

_OEMBED = {"youtube": "https://www.youtube.com/oembed?format=json&url=",
           "tiktok": "https://www.tiktok.com/oembed?url=",
           "vimeo": "https://vimeo.com/api/oembed.json?url=",
           "dailymotion": "https://www.dailymotion.com/services/oembed?format=json&url=",
           "x": "https://publish.twitter.com/oembed?omit_script=1&url=",
           "facebook": "https://www.facebook.com/plugins/video/oembed.json/?url=",
           "instagram": "https://api.instagram.com/oembed/?url="}

def _fast_oembed(url, key, platform):
    ep = _OEMBED.get(key)
    if not ep: return None
    d = _http_json(ep + urllib.parse.quote(url, safe=""), timeout=5)
    if not d.get("title"): return None
    return MediaInfo(url=url, title=d["title"], duration=float(d.get("duration") or 0),
                     thumbnail=d.get("thumbnail_url") or "",
                     uploader=d.get("author_name") or "", platform=platform,
                     source="oembed", webpage_url=url)

def analyze_fast(url, lang=None):
    """Instant analysis: cache -> InnerTube (YouTube) / oEmbed. None if unavailable."""
    t0 = time.time()
    hit = _cache_get(url)
    if hit:
        hit.fetched_in = time.time() - t0
        return hit
    key, platform = detect_platform(url, lang)
    info = None
    try:
        info = _fast_youtube(url) if key == "youtube" else _fast_oembed(url, key, platform)
    except Exception:
        info = None
    if info:
        info.fetched_in = time.time() - t0
        _cache_put(url, info)
    return info


def analyze(url, playlist=True, lang=None):
    """Extract metadata without downloading. Returns MediaInfo."""
    import yt_dlp
    if not is_valid_url(url):
        raise ValueError(tr("err_invalid_url", lang))
    _, platform = detect_platform(url, lang)
    if playlist and "list=" not in url:
        fast = analyze_fast(url, lang)
        if fast and fast.formats:
            return fast
    opts = _base_opts()
    opts.update({"skip_download": True, "extract_flat": "in_playlist" if playlist else False,
                 "noplaylist": not playlist})
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(url, download=False)
    if info is None:
        raise ValueError(tr("err_analyze_failed", lang))
    entries = info.get("entries")
    if entries is not None:
        items = []
        for e in entries:
            if not e:
                continue
            eurl = e.get("url") or e.get("webpage_url") or ""
            if e.get("ie_key") and e.get("id") and not eurl.startswith("http"):
                eurl = e.get("webpage_url") or eurl
            if eurl:
                items.append({"url": eurl, "title": e.get("title") or tr("untitled", lang),
                              "duration": e.get("duration") or 0})
        return MediaInfo(url=url, title=info.get("title") or tr("playlist", lang),
                         platform=platform, is_playlist=True, entries=items,
                         thumbnail=info.get("thumbnail") or "",
                         uploader=info.get("uploader") or "")
    heights = sorted({f.get("height") for f in info.get("formats") or []
                      if f.get("height") and f.get("vcodec") not in (None, "none")},
                     reverse=True)
    return MediaInfo(
        url=url, title=info.get("title") or tr("untitled", lang),
        duration=info.get("duration") or 0,
        thumbnail=info.get("thumbnail") or "",
        uploader=info.get("uploader") or info.get("channel") or "",
        platform=platform, heights=heights,
        webpage_url=info.get("webpage_url") or url)


def format_selector(height, fmt):
    """yt-dlp format string for requested height (0 = best) and container.

    Video formats ALWAYS require a real video stream and never fall back
    to an audio-only format (the V1.0 audio-only MP4 bug). MP4 prefers
    H.264 video + AAC audio so the result plays everywhere without
    re-encoding; other codecs are normalised afterwards with FFmpeg.
    """
    limit = f"[height<=?{height}]" if height else ""
    if fmt == "MP3":
        return "bestaudio[acodec!=none]/bestaudio/best"
    # "!=?none" excludes formats KNOWN to lack the stream while still
    # allowing direct-file formats whose codecs yt-dlp does not know;
    # ffprobe verification afterwards rejects any audio-only result.
    bv = f"bestvideo[vcodec!=?none]{limit}"
    ba = "bestaudio[acodec!=?none]"
    combined = f"best[vcodec!=?none][acodec!=?none]{limit}"
    if fmt == "MP4":
        return (f"{bv}[vcodec^=avc1]+{ba}[acodec^=mp4a]/"
                f"{bv}[vcodec*=avc]+{ba}[acodec*=mp4a]/"
                f"{bv}[ext=mp4]+{ba}[ext=m4a]/"
                f"{bv}+{ba}/"
                f"{combined}[ext=mp4]/{combined}")
    if fmt == "WEBM":
        return (f"{bv}[ext=webm]+{ba}[ext=webm]/"
                f"{bv}+{ba}/"
                f"{combined}[ext=webm]/{combined}")
    # MKV keeps the best streams as-is
    return f"{bv}+{ba}/{combined}"


class DownloadCancelled(Exception):
    pass


# Status codes are language-neutral; the UI localizes them for display.
STATUS_WAITING = "waiting"
STATUS_DOWNLOADING = "downloading"
STATUS_PAUSED = "paused"
STATUS_DONE = "done"
STATUS_ERROR = "error"


@dataclass
class DownloadTask:
    url: str
    title: str = ""
    height: int = 0            # 0 = best available
    fmt: str = "MP4"           # MP4 / MKV / WEBM / MP3
    folder: str = ""
    status: str = STATUS_WAITING
    percent: float = 0.0
    speed: float = 0.0
    eta: float = None
    size: float = 0.0
    filepath: str = ""
    error: str = ""
    platform: str = ""
    created: float = field(default_factory=time.time)

    def to_history(self):
        d = asdict(self)
        d.pop("speed", None); d.pop("eta", None)
        return d


# ------------------------------------------------------- probe / verify / fix
def probe_media(path):
    """ffprobe stream summary: {video: codec|None, audio: codec|None,
    height, duration}. Returns None if ffprobe is unavailable/fails."""
    _, ffprobe = ffmpeg_paths()
    if not ffprobe or not path or not Path(path).is_file():
        return None
    flags = subprocess.CREATE_NO_WINDOW if sys.platform.startswith("win") else 0
    try:
        out = subprocess.run(
            [ffprobe, "-v", "error", "-show_streams", "-show_format",
             "-of", "json", str(path)],
            capture_output=True, text=True, encoding="utf-8",
            errors="replace", timeout=60, creationflags=flags)
        data = json.loads(out.stdout or "{}")
    except Exception:
        return None
    result = {"video": None, "audio": None, "height": 0, "duration": 0.0}
    for s in data.get("streams") or []:
        if s.get("codec_type") == "video" and result["video"] is None:
            # skip attached pictures (cover art) masquerading as video
            if (s.get("disposition") or {}).get("attached_pic"):
                continue
            result["video"] = s.get("codec_name")
            result["height"] = s.get("height") or 0
        elif s.get("codec_type") == "audio" and result["audio"] is None:
            result["audio"] = s.get("codec_name")
    try:
        result["duration"] = float((data.get("format") or {}).get("duration") or 0)
    except Exception:
        pass
    return result


def _run_ffmpeg(args, lang=None, error_key="err_convert_failed"):
    ffmpeg, _ = ffmpeg_paths()
    if not ffmpeg:
        raise RuntimeError(tr("err_ffmpeg_required", lang))
    flags = subprocess.CREATE_NO_WINDOW if sys.platform.startswith("win") else 0
    proc = subprocess.run([ffmpeg, "-hide_banner", "-loglevel", "error",
                           "-y"] + args,
                          capture_output=True, text=True, encoding="utf-8",
                          errors="replace", creationflags=flags)
    if proc.returncode != 0:
        raise RuntimeError(tr(error_key, lang) +
                           (f" ({proc.stderr.strip()[:200]})"
                            if proc.stderr and proc.stderr.strip() else ""))
    return proc


_PART_RE = re.compile(r"\.f\d+\.[^.]+$")


def _find_unmerged_parts(filepath):
    """Locate yt-dlp .fNNN part files next to filepath (merge didn't run)."""
    p = Path(filepath)
    if not p.parent.is_dir():
        return []
    base = _PART_RE.sub("", p.name)
    stem = base.rsplit(".", 1)[0] if "." in base else base
    parts = []
    for cand in p.parent.iterdir():
        if cand.is_file() and _PART_RE.search(cand.name) \
                and _PART_RE.sub("", cand.name).rsplit(".", 1)[0] == stem:
            parts.append(cand)
    return parts


def _merge_parts(parts, dest, lang=None):
    """Merge separate video/audio part files into dest with FFmpeg."""
    video = audio = None
    for part in parts:
        info = probe_media(part)
        if not info:
            continue
        if info["video"] and video is None:
            video = part
        elif info["audio"] and not info["video"] and audio is None:
            audio = part
    if video is None:
        return None
    if audio is None:
        return str(video)
    tmp = dest.with_name(dest.stem + ".merged" + dest.suffix)
    _run_ffmpeg(["-i", str(video), "-i", str(audio),
                 "-map", "0:v:0", "-map", "1:a:0", "-c", "copy",
                 str(tmp)], lang, "err_merge_failed")
    tmp.replace(dest)
    for part in (video, audio):
        try:
            part.unlink()
        except Exception:
            pass
    return str(dest)


def verify_and_fix(filepath, fmt, lang=None):
    """Verify the downloaded file really contains picture+sound and
    normalise it for the requested container. Returns final path.

    Raises RuntimeError (localized) instead of ever reporting success for
    an audio-only / video-only / missing file.
    """
    fmt = (fmt or "MP4").upper()
    if not filepath:
        raise RuntimeError(tr("err_no_output", lang))
    path = Path(filepath)
    ffmpeg, ffprobe = ffmpeg_paths()
    if not ffmpeg or not ffprobe:
        raise RuntimeError(tr("err_ffmpeg_required", lang))

    # 1) If the merge never happened, yt-dlp leaves .fNNN part files.
    info = probe_media(path) if path.is_file() else None
    needs_parts = (info is None or (fmt != "MP3" and
                                    (not info["video"] or not info["audio"])))
    if needs_parts:
        parts = _find_unmerged_parts(path)
        if parts:
            dest = path if path.suffix else path.with_suffix("." + fmt.lower())
            if _PART_RE.search(dest.name):
                dest = Path(_PART_RE.sub("", dest.name))
                dest = path.parent / (dest.stem + "." + fmt.lower())
            merged = _merge_parts(parts, dest, lang)
            if merged:
                path = Path(merged)
                info = probe_media(path)

    if not path.is_file():
        raise RuntimeError(tr("err_no_output", lang))
    if info is None:
        info = probe_media(path)
    if info is None:
        raise RuntimeError(tr("err_ffmpeg", lang))

    # 2) Stream verification — the heart of the V2.0 fix.
    if fmt == "MP3":
        if not info["audio"]:
            raise RuntimeError(tr("err_no_audio_stream", lang))
    else:
        if not info["video"]:
            raise RuntimeError(tr("err_no_video_stream", lang))
        if not info["audio"]:
            raise RuntimeError(tr("err_no_audio_stream", lang))

    # 3) Container/codec normalisation (never just rename the extension).
    if fmt == "MP4":
        if path.suffix.lower() != ".mp4" or info["video"] != "h264" \
                or info["audio"] != "aac":
            dest = path.with_suffix(".mp4")
            tmp = dest.with_name(dest.stem + ".converting.mp4")
            if info["video"] == "h264" and info["audio"] == "aac":
                args = ["-i", str(path), "-map", "0:v:0", "-map", "0:a:0",
                        "-c", "copy", "-movflags", "+faststart", str(tmp)]
            else:
                args = ["-i", str(path), "-map", "0:v:0", "-map", "0:a:0",
                        "-c:v", "libx264", "-preset", "medium", "-crf", "19",
                        "-pix_fmt", "yuv420p",
                        "-c:a", "aac", "-b:a", "192k",
                        "-movflags", "+faststart", str(tmp)]
            _run_ffmpeg(args, lang)
            if dest != path and dest.exists():
                dest.unlink()
            tmp.replace(dest)
            if dest != path:
                try:
                    path.unlink()
                except Exception:
                    pass
            path = dest
    elif fmt == "MP3":
        if path.suffix.lower() != ".mp3" or info["audio"] != "mp3":
            dest = path.with_suffix(".mp3")
            tmp = dest.with_name(dest.stem + ".converting.mp3")
            _run_ffmpeg(["-i", str(path), "-vn", "-c:a", "libmp3lame",
                         "-b:a", "192k", str(tmp)], lang)
            if dest != path and dest.exists():
                dest.unlink()
            tmp.replace(dest)
            if dest != path:
                try:
                    path.unlink()
                except Exception:
                    pass
            path = dest
    elif path.suffix.lower() != "." + fmt.lower():
        # MKV/WEBM: remux into the requested container (re-encode only
        # if a plain stream copy is not accepted by the container).
        dest = path.with_suffix("." + fmt.lower())
        tmp = dest.with_name(dest.stem + ".converting" + dest.suffix)
        try:
            _run_ffmpeg(["-i", str(path), "-map", "0:v:0", "-map", "0:a:0",
                         "-c", "copy", str(tmp)], lang)
        except RuntimeError:
            if fmt == "WEBM":
                _run_ffmpeg(["-i", str(path), "-map", "0:v:0", "-map", "0:a:0",
                             "-c:v", "libvpx-vp9", "-crf", "30", "-b:v", "0",
                             "-c:a", "libopus", "-b:a", "160k", str(tmp)], lang)
            else:
                raise
        if dest != path and dest.exists():
            dest.unlink()
        tmp.replace(dest)
        if dest != path:
            try:
                path.unlink()
            except Exception:
                pass
        path = dest

    # 4) Final verification of the file we are about to call successful.
    final = probe_media(path)
    if not final:
        raise RuntimeError(tr("err_ffmpeg", lang))
    if fmt == "MP3":
        if not final["audio"]:
            raise RuntimeError(tr("err_no_audio_stream", lang))
    elif not final["video"]:
        raise RuntimeError(tr("err_no_video_stream", lang))
    elif not final["audio"]:
        raise RuntimeError(tr("err_no_audio_stream", lang))
    elif fmt == "MP4" and (final["video"] != "h264" or final["audio"] != "aac"):
        raise RuntimeError(tr("err_convert_failed", lang))
    return str(path)


def _chunked_download(url, dest, ua, progress=None, cancel_flag=None):
    """1MB Range chunks (googlevideo 403s open-ended GETs), resume-aware."""
    dest = Path(dest); done = dest.stat().st_size if dest.exists() else 0
    total = 0
    with open(dest, "ab") as fh:
        while True:
            if cancel_flag and cancel_flag(): raise DownloadCancelled()
            end = done + 1048576 - 1
            req = urllib.request.Request(url, headers={
                "User-Agent": ua, "Range": f"bytes={done}-{end}"})
            try:
                with urllib.request.urlopen(req, timeout=30) as r:
                    cr = r.headers.get("Content-Range") or ""
                    m = re.search(r"/(\d+)", cr)
                    if m: total = int(m.group(1))
                    data = r.read()
            except urllib.error.HTTPError as e:
                if e.code == 416 and done: break
                raise
            if not data: break
            fh.write(data); done += len(data)
            if progress: progress(done, total)
            if total and done >= total: break
    return str(dest)

def _direct_youtube(task, progress_cb, cancel_flag, lang=None):
    """Fast direct download for YouTube MP3/MP4; None -> caller uses yt-dlp."""
    info = analyze_fast(task.url, lang)
    if not info or not info.formats: return None
    fmts = [f for f in info.formats if f.get("url")]
    audios = sorted([f for f in fmts if f["vcodec"] == "none" and f["acodec"].startswith("mp4a")],
                    key=lambda f: f["tbr"], reverse=True)
    if not audios: return None
    folder = Path(task.folder); folder.mkdir(parents=True, exist_ok=True)
    safe = re.sub(r'[\\/:*?"<>|]', "_", task.title or info.title)[:120].strip() or "video"
    task.title = task.title or info.title
    def prog(done, total):
        if total:
            task.percent = 100.0 * done / total; task.size = total
        if progress_cb: progress_cb(task)
    if task.fmt == "MP3":
        src = folder / (safe + ".m4a.part")
        _chunked_download(audios[0]["url"], src, STREAM_UA, prog, cancel_flag)
        ffmpeg, _ = ffmpeg_paths()
        out = folder / (safe + ".mp3")
        flags = subprocess.CREATE_NO_WINDOW if sys.platform.startswith("win") else 0
        r = subprocess.run([ffmpeg, "-y", "-i", str(src), "-vn", "-codec:a",
                            "libmp3lame", "-q:a", "2", str(out)],
                           capture_output=True, timeout=600, creationflags=flags)
        src.unlink(missing_ok=True)
        if r.returncode != 0 or not out.is_file(): return None
        return str(out)
    if task.fmt == "MP4":
        vids = sorted([f for f in fmts if f["vcodec"].startswith("avc1")
                       and (not task.height or f["height"] <= task.height)],
                      key=lambda f: f["height"], reverse=True)
        if not vids: return None
        vp, ap = folder / (safe + ".v.part"), folder / (safe + ".a.part")
        _chunked_download(vids[0]["url"], vp, STREAM_UA, prog, cancel_flag)
        _chunked_download(audios[0]["url"], ap, STREAM_UA, prog, cancel_flag)
        ffmpeg, _ = ffmpeg_paths()
        out = folder / (safe + ".mp4")
        flags = subprocess.CREATE_NO_WINDOW if sys.platform.startswith("win") else 0
        r = subprocess.run([ffmpeg, "-y", "-i", str(vp), "-i", str(ap), "-c", "copy",
                            "-movflags", "+faststart", str(out)],
                           capture_output=True, timeout=900, creationflags=flags)
        vp.unlink(missing_ok=True); ap.unlink(missing_ok=True)
        if r.returncode != 0 or not out.is_file(): return None
        return str(out)
    return None


def download(task, progress_cb=None, cancel_flag=None, lang=None):
    """Download one task. progress_cb(task) called on updates.

    cancel_flag: callable returning True to pause/abort; partial files are
    kept (continuedl) so resuming the same task continues where possible.
    The result is verified with ffprobe (video+audio for video formats)
    before success is reported. Returns final file path.
    """
    if not find_ffmpeg():
        raise RuntimeError(tr("err_ffmpeg_required", lang))
    fp = None
    if detect_platform(task.url, lang)[0] == "youtube" and task.fmt in ("MP3", "MP4"):
        try:
            fp = _direct_youtube(task, progress_cb, cancel_flag, lang)
        except DownloadCancelled:
            raise
        except Exception:
            fp = None
    if fp:
        pass
    elif external_ytdlp():
        ext_bin = external_ytdlp()
        fp = _download_subprocess(task, ext_bin, progress_cb, cancel_flag, lang)
    else:
        fp = _download_module(task, progress_cb, cancel_flag, lang)
    fp = verify_and_fix(fp, task.fmt, lang)
    task.filepath = fp
    task.percent = 100.0
    try:
        task.size = Path(fp).stat().st_size
    except Exception:
        pass
    if progress_cb:
        progress_cb(task)
    return fp


def _download_module(task, progress_cb, cancel_flag, lang=None):
    import yt_dlp
    Path(task.folder).mkdir(parents=True, exist_ok=True)
    state = {"file": ""}

    def hook(d):
        if cancel_flag and cancel_flag():
            raise DownloadCancelled()
        if d["status"] == "downloading":
            total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
            done = d.get("downloaded_bytes") or 0
            task.percent = (100.0 * done / total) if total else 0.0
            task.speed = d.get("speed") or 0
            task.eta = d.get("eta")
            task.size = total
            if progress_cb:
                progress_cb(task)
        elif d["status"] == "finished":
            state["file"] = d.get("filename") or state["file"]
            task.percent = 100.0
            if progress_cb:
                progress_cb(task)

    opts = _base_opts()
    opts.update({
        "extractor_args": {"youtube": {"player_client": ["android_vr", "ios", "web_safari", "tv"]}},
        "format": format_selector(task.height, task.fmt),
        "outtmpl": os.path.join(task.folder, "%(title).150s [%(id)s].%(ext)s"),
        "noplaylist": True,
        "continuedl": True,
        "progress_hooks": [hook],
        "postprocessor_hooks": [lambda d: None],
    })
    if task.fmt == "MP3":
        opts["postprocessors"] = [{
            "key": "FFmpegExtractAudio", "preferredcodec": "mp3",
            "preferredquality": "192"}]
    else:
        opts["merge_output_format"] = task.fmt.lower()
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(task.url, download=True)
        if info:
            task.title = task.title or info.get("title") or task.title
            req = info.get("requested_downloads") or []
            if req and req[0].get("filepath"):
                state["file"] = req[0]["filepath"]
    fp = state["file"]
    if task.fmt == "MP3" and fp and not fp.lower().endswith(".mp3"):
        cand = str(Path(fp).with_suffix(".mp3"))
        if Path(cand).is_file():
            fp = cand
    return fp


_PROGRESS_RE = re.compile(
    r"\[download\]\s+([\d.]+)% of ~?\s*([\d.]+)(KiB|MiB|GiB|B)"
    r"(?: at\s+([\d.]+)(KiB|MiB|GiB|B)/s)?(?: ETA\s+([\d:]+))?")
_UNIT = {"B": 1, "KiB": 1024, "MiB": 1024 ** 2, "GiB": 1024 ** 3}


def _download_subprocess(task, binary, progress_cb, cancel_flag, lang=None):
    """Download via standalone yt-dlp binary (installed by in-app updater)."""
    Path(task.folder).mkdir(parents=True, exist_ok=True)
    cmd = [binary, "--newline", "--no-playlist", "--continue",
           "--http-chunk-size", "1M", "--concurrent-fragments", "8",
           "--extractor-args", "youtube:player_client=android_vr,ios,web_safari,tv",
           "-f", format_selector(task.height, task.fmt),
           "-o", os.path.join(task.folder, "%(title).150s [%(id)s].%(ext)s"),
           "--print", "after_move:filepath"]
    ff = find_ffmpeg()
    if ff:
        cmd += ["--ffmpeg-location", ff]
    if task.fmt == "MP3":
        cmd += ["-x", "--audio-format", "mp3", "--audio-quality", "192K"]
    else:
        cmd += ["--merge-output-format", task.fmt.lower()]
    cmd.append(task.url)
    flags = subprocess.CREATE_NO_WINDOW if sys.platform.startswith("win") else 0
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, encoding="utf-8", errors="replace",
                            creationflags=flags)
    filepath, last = "", ""
    for line in proc.stdout:
        last = line.strip()
        if cancel_flag and cancel_flag():
            proc.terminate()
            raise DownloadCancelled()
        m = _PROGRESS_RE.search(line)
        if m:
            task.percent = float(m.group(1))
            task.size = float(m.group(2)) * _UNIT[m.group(3)]
            task.speed = float(m.group(4)) * _UNIT[m.group(5)] if m.group(4) else 0
            if m.group(6):
                parts = [int(x) for x in m.group(6).split(":")]
                task.eta = sum(p * 60 ** i for i, p in enumerate(reversed(parts)))
            if progress_cb:
                progress_cb(task)
        elif os.path.isabs(last) and Path(last).suffix:
            filepath = last
    proc.wait()
    if proc.returncode != 0:
        raise RuntimeError(last or tr("err_download_failed", lang))
    return filepath


# ---------------------------------------------------------------- history ---
class JsonStore:
    def __init__(self, filename, default):
        self.path = app_data_dir() / filename
        self.default = default
        self.data = self._load()

    def _load(self):
        try:
            return json.loads(self.path.read_text(encoding="utf-8"))
        except Exception:
            return json.loads(json.dumps(self.default))

    def save(self):
        try:
            self.path.write_text(json.dumps(self.data, ensure_ascii=False, indent=1),
                                 encoding="utf-8")
        except Exception:
            pass


# ------------------------------------------------------------- yt-dlp update
def ytdlp_version(lang=None):
    try:
        import yt_dlp
        return yt_dlp.version.__version__
    except Exception:
        return tr("unknown", lang)


def latest_ytdlp_version():
    req = urllib.request.Request(
        "https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest",
        headers={"User-Agent": "SmartVideoDownloader"})
    with urllib.request.urlopen(req, timeout=20) as r:
        return json.load(r)["tag_name"]


def update_ytdlp(progress_cb=None, lang=None):
    """Update the engine.

    Source installs: pip upgrade. Frozen EXE: download the official
    standalone yt-dlp binary into the app-data folder; downloads then use it.
    Returns a human-readable localized result.
    """
    if not getattr(sys, "frozen", False):
        flags = subprocess.CREATE_NO_WINDOW if sys.platform.startswith("win") else 0
        subprocess.check_call([sys.executable, "-m", "pip", "install", "-U", "yt-dlp"],
                              creationflags=flags)
        return tr("update_pip_done", lang)
    name = _exe_name("yt-dlp")
    url = f"https://github.com/yt-dlp/yt-dlp/releases/latest/download/{name}"
    dest_dir = app_data_dir() / "bin"
    dest_dir.mkdir(parents=True, exist_ok=True)
    tmp = dest_dir / (name + ".tmp")
    req = urllib.request.Request(url, headers={"User-Agent": "SmartVideoDownloader"})
    with urllib.request.urlopen(req, timeout=60) as r, open(tmp, "wb") as f:
        total = int(r.headers.get("Content-Length") or 0)
        done = 0
        while True:
            chunk = r.read(1 << 16)
            if not chunk:
                break
            f.write(chunk)
            done += len(chunk)
            if progress_cb and total:
                progress_cb(100.0 * done / total)
    tmp.replace(dest_dir / name)
    if not sys.platform.startswith("win"):
        os.chmod(dest_dir / name, 0o755)
    return tr("update_binary_done", lang)

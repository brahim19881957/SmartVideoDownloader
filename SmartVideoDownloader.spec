# PyInstaller spec - Smart Video Downloader Pro V2.4.1
# Builds a single portable EXE (SmartVideoDownloader_Portable.exe), no console.
# FAILS the build if FFmpeg/FFprobe are missing: without them merging and
# verification cannot work (the V1.0 audio-only MP4 bug).
import os
import sys

block_cipher = None
binaries = []
for name in ("ffmpeg.exe", "ffprobe.exe"):
    p = os.path.join("bin", name)
    if not os.path.isfile(p):
        sys.exit(f"ERROR: {p} is missing - download FFmpeg essentials and "
                 f"place ffmpeg.exe + ffprobe.exe in bin/ before building. "
                 f"Refusing to build an EXE without FFmpeg.")
    binaries.append((p, "bin"))

datas = [("assets/icon.png", "assets"),
         ("src/i18n/ar.json", "i18n"),
         ("src/i18n/fr.json", "i18n"),
         ("src/i18n/en.json", "i18n")]

a = Analysis(
    ["src/main.py"],
    pathex=["src"],
    binaries=binaries,
    datas=datas,
    hiddenimports=["yt_dlp"],
    collect_all=["yt_dlp"],
    hookspath=[], runtime_hooks=[], excludes=["tkinter"],
    cipher=block_cipher, noarchive=False,
)
pyz = PYZ(a.pure, a.zipped_data, cipher=block_cipher)
exe = EXE(
    pyz, a.scripts, a.binaries, a.zipfiles, a.datas, [],
    name="SmartVideoDownloader_Portable",
    debug=False, strip=False, upx=False,
    console=False,            # no CMD window
    icon="assets/icon.ico",
)

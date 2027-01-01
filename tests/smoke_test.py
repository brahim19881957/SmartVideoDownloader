# -*- coding: utf-8 -*-
"""Smoke test V2.0: platform detection, i18n, format selector rules,
analyze, real MP4 download verified h264+aac by ffprobe, MP3, unmerged
parts merging, codec re-encode, audio-only rejection, errors.
Uses a small CC0 sample video. Run: python tests/smoke_test.py
"""
import json
import subprocess
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "src"))
import core  # noqa: E402

SAMPLE = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"


def test_selector():
    for fmt in ("MP4", "MKV", "WEBM"):
        sel = core.format_selector(720, fmt)
        assert "bestvideo[vcodec!=?none][height<=?720]" in sel, sel
        assert "bestaudio[acodec!=?none]" in sel, sel
        assert "best[vcodec!=?none][acodec!=?none]" in sel, sel
        # never an audio-only or unconstrained fallback for video
        for alt in sel.split("/"):
            assert alt.startswith(("bestvideo[", "bestaudio[", "best[")), alt
            if alt.startswith("best["):
                assert "[vcodec!=?none][acodec!=?none]" in alt, alt
        assert "bv*" not in sel and "/b[" not in sel, sel
    mp4 = core.format_selector(1080, "MP4")
    assert "[vcodec^=avc1]" in mp4 and "[acodec^=mp4a]" in mp4, mp4
    assert core.format_selector(0, "MP3").startswith("bestaudio")
    assert "[height<=" not in core.format_selector(0, "MP4")
    print("format selector rules: OK")


def test_i18n():
    base = Path(__file__).resolve().parent.parent / "src" / "i18n"
    data = {lang: json.loads((base / f"{lang}.json").read_text(encoding="utf-8"))
            for lang in ("ar", "fr", "en")}
    assert set(data["ar"]) == set(data["fr"]) == set(data["en"]), \
        "translation key sets differ"
    for lang in data:
        assert core.tr("status_done", lang) != "status_done"
        assert core.tr("err_no_video_stream", lang)
    assert core.tr("status_done", "ar") != core.tr("status_done", "fr")
    print(f"i18n: OK ({len(data['ar'])} keys x 3 languages)")


def _ffmpeg(*args):
    ffmpeg, _ = core.ffmpeg_paths()
    subprocess.run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y", *args],
                   check=True)


def test_verify_and_fix(tmp):
    tmp = Path(tmp)
    # synthetic vp9+opus webm -> MP4 must re-encode to h264+aac
    webm = tmp / "clip [x1].webm"
    _ffmpeg("-f", "lavfi", "-i", "testsrc=duration=2:size=320x240:rate=15",
            "-f", "lavfi", "-i", "sine=frequency=440:duration=2",
            "-c:v", "libvpx-vp9", "-b:v", "200k", "-c:a", "libopus",
            "-shortest", str(webm))
    out = core.verify_and_fix(str(webm), "MP4", "en")
    info = core.probe_media(out)
    assert out.endswith(".mp4") and info["video"] == "h264" \
        and info["audio"] == "aac", (out, info)
    print("webm vp9/opus -> mp4 h264/aac re-encode: OK", info)

    # unmerged .fNNN parts (merge never ran) -> merged + verified
    vpart = tmp / "movie [y2].f137.mp4"
    apart = tmp / "movie [y2].f140.m4a"
    _ffmpeg("-f", "lavfi", "-i", "testsrc=duration=2:size=320x240:rate=15",
            "-an", "-c:v", "libx264", str(vpart))
    _ffmpeg("-f", "lavfi", "-i", "sine=frequency=330:duration=2",
            "-vn", "-c:a", "aac", str(apart))
    # yt-dlp would report the audio part as the "result" in the V1 bug
    out = core.verify_and_fix(str(apart), "MP4", "en")
    info = core.probe_media(out)
    assert info["video"] == "h264" and info["audio"] == "aac", (out, info)
    assert not vpart.exists() and not apart.exists()
    print("unmerged .fNNN parts merged: OK ->", Path(out).name, info)

    # audio-only file renamed .mp4 must be REJECTED, never success
    fake = tmp / "fake [z3].mp4"
    _ffmpeg("-f", "lavfi", "-i", "sine=frequency=220:duration=1",
            "-vn", "-c:a", "aac", str(fake))
    try:
        core.verify_and_fix(str(fake), "MP4", "en")
        raise AssertionError("audio-only MP4 was accepted!")
    except RuntimeError as e:
        print("audio-only MP4 rejected: OK -", e)


def main():
    assert core.APP_VERSION == "2.4.1"
    # platform detection
    assert core.detect_platform("https://www.youtube.com/watch?v=x")[0] == "youtube"
    assert core.detect_platform("https://www.tiktok.com/@a/video/1")[0] == "tiktok"
    assert core.detect_platform("https://x.com/a/status/1")[0] == "x"
    assert core.detect_platform("https://fb.watch/abc")[0] == "facebook"
    print("platform detection: OK")

    test_selector()
    test_i18n()

    assert core.find_ffmpeg(), "ffmpeg not found"
    print("ffmpeg:", core.find_ffmpeg())

    with tempfile.TemporaryDirectory() as tmp:
        test_verify_and_fix(tmp)

    info = core.analyze(SAMPLE)
    print("analyze:", info.title, "| duration:", info.duration,
          "| heights:", info.heights)
    assert info.title

    with tempfile.TemporaryDirectory() as tmp:
        task = core.DownloadTask(url=SAMPLE, title=info.title, height=720,
                                 fmt="MP4", folder=tmp, platform=info.platform)
        seen = []
        path = core.download(task, progress_cb=lambda t: seen.append(t.percent))
        size = Path(path).stat().st_size
        probe = core.probe_media(path)
        print(f"download MP4: {path} ({size} bytes, progress events={len(seen)})")
        print("ffprobe:", probe)
        assert size > 10000 and task.percent == 100
        assert probe["video"] == "h264" and probe["audio"] == "aac", probe
        assert probe["height"] and probe["height"] <= 720

        task2 = core.DownloadTask(url=SAMPLE, title=info.title, height=0,
                                  fmt="MP3", folder=tmp, platform=info.platform)
        path2 = core.download(task2)
        size2 = Path(path2).stat().st_size
        probe2 = core.probe_media(path2)
        print(f"extract MP3: {path2} ({size2} bytes) ffprobe: {probe2}")
        assert path2.lower().endswith(".mp3") and size2 > 1000
        assert probe2["audio"] == "mp3" and not probe2["video"]

    # error handling, localized
    try:
        core.analyze("not a url")
        raise AssertionError("should have raised")
    except ValueError as e:
        print("invalid URL error (Arabic):", e)
    try:
        core.analyze("https://example.com/no-video-here-404")
        print("unsupported page: no exception (extractor returned something)")
    except Exception as e:
        print("unsupported page error (Arabic):", core.friendly_error(e))
        print("unsupported page error (French):", core.friendly_error(e, "fr"))
    print("ALL SMOKE TESTS PASSED")


if __name__ == "__main__":
    main()

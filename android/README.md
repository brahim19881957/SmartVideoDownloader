# Smart Video Downloader Pro — Android V2.0
Native Android app (Java, no WebView). Package dz.smartvideo.downloader, minSdk 29, targetSdk 34.
Engine: youtubedl-android 0.18.1 (bundled yt-dlp + FFmpeg native, arm64-v8a + armeabi-v7a).
Developer: الأستاذ إبراهيم الخليل.

## Build signed APK locally (no Gradle)
    bash build-manual.sh [output.apk]
Downloads engine AARs/deps from Maven Central into .deps/, builds with javac+d8+aapt2,
signs with release.keystore (created on first run — keep it private, exclude from source zips).

## Build APK + AAB with Gradle / CI
Copy .github/workflows/android.yml to the repository root .github/workflows/ (adjust paths
if android/ is not at repo root), or run locally with Gradle 8.7 + JDK 17:
    gradle wrapper --gradle-version 8.7 && ./gradlew assembleRelease bundleRelease

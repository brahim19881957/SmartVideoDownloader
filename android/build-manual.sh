#!/usr/bin/env bash
# Manual signed-APK build (no Gradle): javac + d8 + aapt2.
# Engine: io.github.junkfood02.youtubedl-android 0.18.1 (yt-dlp + FFmpeg native).
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_SDK:-$HOME/workspace/shahadat-editor/android-sdk}"
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
DEPS=.deps; WORK=.work
VER=0.18.1
BASE=https://repo1.maven.org/maven2
mkdir -p "$DEPS" "$WORK"

dl() { [ -f "$DEPS/$2" ] || curl -fsSL -o "$DEPS/$2" "$1"; }
for a in library ffmpeg common; do
  dl "$BASE/io/github/junkfood02/youtubedl-android/$a/$VER/$a-$VER.aar" "$a-$VER.aar"
done
dl "$BASE/org/jetbrains/kotlin/kotlin-stdlib/1.7.22/kotlin-stdlib-1.7.22.jar" kotlin-stdlib.jar
dl "$BASE/com/fasterxml/jackson/core/jackson-databind/2.11.1/jackson-databind-2.11.1.jar" jackson-databind.jar
dl "$BASE/com/fasterxml/jackson/core/jackson-core/2.11.1/jackson-core-2.11.1.jar" jackson-core.jar
dl "$BASE/com/fasterxml/jackson/core/jackson-annotations/2.11.1/jackson-annotations-2.11.1.jar" jackson-annotations.jar
dl "$BASE/commons-io/commons-io/2.5/commons-io-2.5.jar" commons-io.jar
# commons-compress: REQUIRED by youtubedl-android common (unzips python/ffmpeg payloads at init); omitting it crashed V2.0 on launch with NoClassDefFoundError
dl "$BASE/org/apache/commons/commons-compress/1.12/commons-compress-1.12.jar" commons-compress.jar
dl "$BASE/org/tukaani/xz/1.9/xz-1.9.jar" xz.jar
dl "$BASE/org/jetbrains/kotlin/kotlin-stdlib-jdk8/1.7.22/kotlin-stdlib-jdk8-1.7.22.jar" kotlin-stdlib-jdk8.jar
dl "$BASE/org/jetbrains/kotlin/kotlin-stdlib-jdk7/1.7.22/kotlin-stdlib-jdk7-1.7.22.jar" kotlin-stdlib-jdk7.jar

rm -rf "$WORK/aar" "$WORK/classes" "$WORK/gen" "$WORK/res-compiled"
mkdir -p "$WORK/aar" "$WORK/classes" "$WORK/gen"
for a in library ffmpeg common; do
  mkdir -p "$WORK/aar/$a" && unzip -qo "$DEPS/$a-$VER.aar" -d "$WORK/aar/$a"
done
# yt-dlp payload as raw resource (library opens R.raw.ytdlp)
cp "$WORK/aar/library/res/raw/ytdlp" app/src/main/res/raw/ytdlp

# resources + R classes (app + library package)
"$BT/aapt2" compile --dir app/src/main/res -o "$WORK/res-compiled.zip"
"$BT/aapt2" link -o "$WORK/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  --java "$WORK/gen" \
  --extra-packages com.yausername.youtubedl_android \
  "$WORK/res-compiled.zip"

CP="$ANDROID_JAR:$WORK/aar/library/classes.jar:$WORK/aar/ffmpeg/classes.jar:$WORK/aar/common/classes.jar:$DEPS/kotlin-stdlib.jar:$DEPS/jackson-databind.jar:$DEPS/jackson-core.jar:$DEPS/jackson-annotations.jar:$DEPS/commons-io.jar:$DEPS/commons-compress.jar:$DEPS/xz.jar:$DEPS/kotlin-stdlib-jdk8.jar:$DEPS/kotlin-stdlib-jdk7.jar"
find app/src/main/java "$WORK/gen" -name '*.java' > "$WORK/sources.txt"
javac --release 11 -encoding UTF-8 -cp "$CP" -d "$WORK/classes" @"$WORK/sources.txt"

# dex: app + engine + deps (strip META-INF signatures)
mkdir -p "$WORK/dexin" && rm -rf "$WORK/dexin"/* 
cp -r "$WORK/classes/"* "$WORK/dexin/"
for j in "$WORK/aar/library/classes.jar" "$WORK/aar/ffmpeg/classes.jar" "$WORK/aar/common/classes.jar" \
         "$DEPS/kotlin-stdlib.jar" "$DEPS/jackson-databind.jar" "$DEPS/jackson-core.jar" \
         "$DEPS/jackson-annotations.jar" "$DEPS/commons-io.jar" "$DEPS/commons-compress.jar" "$DEPS/xz.jar" "$DEPS/kotlin-stdlib-jdk8.jar" "$DEPS/kotlin-stdlib-jdk7.jar"; do
  (cd "$WORK/dexin" && unzip -qo "$OLDPWD/$j" -x 'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/*.DSA' 'module-info.class' || true)
done
rm -rf "$WORK/dexin/META-INF"
(cd "$WORK/dexin" && zip -qr ../all-classes.jar .)
"$BT/d8" --release --min-api 29 --lib "$ANDROID_JAR" --output "$WORK" "$WORK/all-classes.jar"

# package: dex + native libs (arm64-v8a + armeabi-v7a only)
cp "$WORK/unsigned.apk" "$WORK/packaged.apk"
(cd "$WORK" && zip -q packaged.apk classes.dex)
for abi in arm64-v8a armeabi-v7a; do
  for src in library ffmpeg; do
    mkdir -p "$WORK/lib/$abi"
    cp "$WORK/aar/$src/jni/$abi/"*.so "$WORK/lib/$abi/"
  done
done
(cd "$WORK" && zip -qr packaged.apk lib)

"$BT/zipalign" -f 4 "$WORK/packaged.apk" "$WORK/aligned.apk"
if [ ! -f release.keystore ]; then
  keytool -genkeypair -keystore release.keystore -alias smartvideo -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass smartvideo -keypass smartvideo \
    -dname "CN=Smart Video Downloader Pro, O=الأستاذ إبراهيم الخليل, C=DZ"
fi
OUT="${1:-$HOME/workspace/smart-video-downloader/SmartVideoDownloader.apk}"
"$BT/apksigner" sign --ks release.keystore --ks-pass pass:smartvideo --key-pass pass:smartvideo \
  --out "$OUT" "$WORK/aligned.apk"
"$BT/apksigner" verify "$OUT"
echo "APK_OK $OUT"

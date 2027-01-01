#!/bin/bash
# Luna Drive build (plain javac + aapt2 + d8, same toolchain as Car Home).
# Usage: ./build.sh [versionName] [versionCode]
set -e
cd "$(dirname "$0")"
VERSION="${1:-1.0.0}"
CODE="${2:-1}"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/android/jdk-17.0.21.1+2}"
SDK="${ANDROID_SDK:-$HOME/workspace/tools/android/sdk}"
BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
export PATH="$JAVA_HOME/bin:$PATH"
# Binary assets are stored as .b64 text in git (outside res/, so aapt2
# never compiles them); decode them into place before building.
mkdir -p res/drawable-nodpi res/raw docs
base64 -d assets-b64/hero_cutout.webp.b64 > res/drawable-nodpi/hero_cutout.webp
base64 -d assets-b64/suzuki_s.webp.b64    > res/drawable-nodpi/suzuki_s.webp
base64 -d assets-b64/welcome_plate.jpg.b64 > res/drawable-nodpi/welcome_plate.jpg
base64 -d assets-b64/welcome_bg.jpg.b64 > res/drawable-nodpi/welcome_bg.jpg
base64 -d assets-b64/welcome_video_end.jpg.b64 > res/drawable-nodpi/welcome_video_end.jpg
base64 -d assets-b64/hero_reflection.webp.b64 > res/drawable-nodpi/hero_reflection.webp # keep resource IDs stable vs v1.6.3 (white-screen guard v1.6.5)
for f in assets-b64/ic_lucide_*.png.b64; do base64 -d "$f" > "res/drawable-nodpi/$(basename "$f" .b64)"; done
base64 -d assets-b64/chime.mp3.b64         > res/raw/chime.mp3
base64 -d assets-b64/music_bed.mp3.b64     > res/raw/music_bed.mp3
base64 -d assets-b64/welcome_voice.mp3.b64 > res/raw/welcome_voice.mp3
base64 -d assets-b64/welcome_video.mp4.b64 > res/raw/welcome_video.mp4
base64 -d assets-b64/vanish_disappear.mp4.b64 > res/raw/vanish_disappear.mp4
base64 -d assets-b64/vanish_end.jpg.b64 > res/drawable-nodpi/vanish_end.jpg
rm -rf assets/vanish_appear; mkdir -p assets/vanish_appear
base64 -d assets-b64/vanish_appear.zip.b64 > build-appear.zip
python3 -m zipfile -e build-appear.zip assets/vanish_appear
rm -f build-appear.zip
# Intro videos as 20fps still-WebP frame sequences (v1.6.26):
# animated WebP delta-blending glitched on the Topway decoder
# and ran on its own clock (sound drift). Still frames draw on
# the normal canvas indexed by the animation timeline, like
# the Vanish appearance frames. res/raw/*.mp4 carry only the
# videos' audio tracks (chimes/dings), started in sync.
rm -rf assets/intro_current assets/intro_vanish assets/intro_current.webp assets/intro_vanish.webp
mkdir -p assets/intro_current assets/intro_vanish
base64 -d assets-b64/intro_current.zip.b64 > build-intro-current.zip
python3 -m zipfile -e build-intro-current.zip assets/intro_current
rm -f build-intro-current.zip
base64 -d assets-b64/intro_vanish.zip.b64 > build-intro-vanish.zip
python3 -m zipfile -e build-intro-vanish.zip assets/intro_vanish
rm -f build-intro-vanish.zip
base64 -d docs/home-mockup.jpg.b64         > docs/home-mockup.jpg
rm -rf build; mkdir -p build/classes build/gen
sed 's/<manifest /<manifest package="app.lunadrive.launcher" /' AndroidManifest.xml > build/AndroidManifest.xml
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -I "$JAR" --manifest build/AndroidManifest.xml \
  --rename-manifest-package "app.lunadrive.launcher" \
  --min-sdk-version 26 --target-sdk-version 36 \
  --version-code "$CODE" --version-name "$VERSION" \
  --java build/gen -A assets -o build/base.apk build/res.zip
javac -encoding UTF-8 -Xlint:all -nowarn --release 11 -cp "$JAR" -d build/classes \
  build/gen/app/lunadrive/launcher/R.java src/app/lunadrive/launcher/*.java
"$BT/d8" --release --min-api 26 --lib "$JAR" --output build build/classes/app/lunadrive/launcher/*.class
(cd build && zip -q base.apk classes.dex)
"$BT/zipalign" -f 4 build/base.apk build/aligned.apk
KS="${KEYSTORE:-$HOME/workspace/tools/android/johal-debug.keystore}"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --out "LunaDrive-$VERSION.apk" build/aligned.apk
ls -l "LunaDrive-$VERSION.apk"

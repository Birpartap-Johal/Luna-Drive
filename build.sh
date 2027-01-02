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
rm -f res/drawable-nodpi/music_aurora.jpg
for name in midnight obsidian; do base64 -d "assets-b64/music_$name.jpg.b64" > "res/drawable-nodpi/music_$name.jpg"; done
base64 -d assets-b64/hero_cutout.webp.b64 > res/drawable-nodpi/hero_cutout.webp
base64 -d assets-b64/suzuki_s.webp.b64    > res/drawable-nodpi/suzuki_s.webp
base64 -d assets-b64/welcome_plate.jpg.b64 > res/drawable-nodpi/welcome_plate.jpg
base64 -d assets-b64/welcome_bg.jpg.b64 > res/drawable-nodpi/welcome_bg.jpg
base64 -d assets-b64/welcome_video_end.jpg.b64 > res/drawable-nodpi/welcome_video_end.jpg
base64 -d assets-b64/hero_reflection.webp.b64 > res/drawable-nodpi/hero_reflection.webp # keep resource IDs stable vs v1.6.3 (white-screen guard v1.6.5)
for f in assets-b64/ic_lucide_*.png.b64; do base64 -d "$f" > "res/drawable-nodpi/$(basename "$f" .b64)"; done
base64 -d assets-b64/chime.mp3.b64         > res/raw/chime.mp3
base64 -d assets-b64/music_bed.mp3.b64     > res/raw/music_bed.mp3
base64 -d assets-b64/vanish_music_bed.mp3.b64 > res/raw/vanish_music_bed.mp3
base64 -d assets-b64/welcome_voice.mp3.b64 > res/raw/welcome_voice.mp3
base64 -d assets-b64/welcome_video.mp4.b64 > res/raw/welcome_video.mp4
base64 -d assets-b64/vanish_disappear.mp4.b64 > res/raw/vanish_disappear.mp4
base64 -d assets-b64/vanish_end.jpg.b64 > res/drawable-nodpi/vanish_end.jpg
base64 -d assets-b64/vanish_video_hq.mp4.b64 > res/raw/vanish_video.mp4
base64 -d assets-b64/vanish_video_end.webp.b64 > res/drawable-nodpi/vanish_video_end.webp
rm -rf assets/intro_current
for a in vanish_appear intro_vanish; do
  rm -rf "assets/$a"; mkdir -p "assets/$a"
  base64 -d "assets-b64/$a.zip.b64" > "build-$a.zip"
  python3 -m zipfile -e "build-$a.zip" "assets/$a"
  rm -f "build-$a.zip"
done
# v1.6.27: intro videos are individual WebP frame sequences in
# assets/ drawn on canvas (every video-surface path failed on
# the Topway unit); welcome_video/vanish_disappear raw files
# now hold the videos' MP3 audio only (names kept for ID
# stability). welcome_plate/welcome_bg are unused tiny
# placeholders kept for resource-ID stability.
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
# v1.6.28: deflate assets + drawables (aapt2 stores WebP);
# raw audio and resources.arsc stay stored for fd/mmap access.
# Frees updater-channel room for the higher-fps intro frames.
python3 - <<'PYEOF'
import zipfile, shutil
src = zipfile.ZipFile('build/base.apk')
with zipfile.ZipFile('build/base2.apk', 'w') as out:
    for i in src.infolist():
        data = src.read(i.filename)
        if i.filename.startswith(('assets/', 'res/drawable')):
            out.writestr(i.filename, data, zipfile.ZIP_DEFLATED, compresslevel=9)
        else:
            out.writestr(i.filename, data, zipfile.ZIP_STORED)
shutil.move('build/base2.apk', 'build/base.apk')
PYEOF
"$BT/zipalign" -f 4 build/base.apk build/aligned.apk
KS="${KEYSTORE:-$HOME/workspace/tools/android/johal-debug.keystore}"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --out "LunaDrive-$VERSION.apk" build/aligned.apk
ls -l "LunaDrive-$VERSION.apk"

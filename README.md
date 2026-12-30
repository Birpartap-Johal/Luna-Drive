# Luna Drive

Johal's own Android car head-unit launcher — plain Java + Canvas, no
dependencies, built for his 1280×800 Topway display (layout lives in the
usable area above the factory NaviBar, theme gradient matched to it).

Home screen mockup: `docs/home-mockup.jpg.b64` (binary assets are stored as
base64 text in this repo; `build.sh` decodes them, or run
`base64 -d docs/home-mockup.jpg.b64 > docs/home-mockup.jpg`).

## Features (v1.0.0)

- **Welcome animation** (~3s, smooth easing): badge glow → SWIFT letters →
  light sweep → hero Swift rises in → headlight flare → "Welcome back,
  Johal" → fade to home. Touch skips; reverse camera always wins.
- **Welcome audio**: chime alone first, then background music fades in,
  welcome voice over the music, music fades out. Each part toggleable.
- **Home**: centred hero car on a glowing teal ring; Speed + full Trip tile
  (this trip, time, Avg. speed, fuel used, last 7 days) on the left;
  Now Playing, live OpenStreetMap card (cached offline), Fuel Log on the
  right; clock/date top-left, weather top-right.
- **Dock**: Home / Apps / Music / Maps + two quick-use app slots
  (long-press to change, like Car Home).
- **Settings hidden inside All apps** — no visible settings button.
  Welcome toggles/interval, theme, speed warning (default 100 km/h, red
  speed + single beep), tile on/off, tap-only update check.
- GPS speed + trip tracking, Topway Bluetooth media controls, weather via
  Open-Meteo — proven modules reused from Johal's Car Home fork (MIT,
  see LICENSE; original Car Home by Tanmay Pandey).
- No RPM/gear shown until an OBD2 dongle is connected (ELM327 support
  inherited from Car Home, in Settings).

## Install

1. Copy `LunaDrive-1.0.0.apk` to the head unit (Google Drive works).
2. Open it and install (allow installs from that app if asked).
3. Open Luna Drive once; Settings opens first — allow Location and
   Song names (notification access), then set Luna Drive as Home screen.
4. Updates later: All apps → Settings → Update Luna Drive (tap-only,
   checks this repo's `version.txt` + `LunaDrive.apk.b64`).

## Build

```sh
./build.sh 1.0.0 1   # versionName versionCode
```

Binary assets (hero image, sounds, mockup) live in git as `.b64` text;
`build.sh` decodes them first. The installable APK for tap-to-update is
`LunaDrive.apk.b64` + `version.txt`.

Needs JDK 17 + Android SDK build-tools 36 (paths overridable via
`JAVA_HOME`, `ANDROID_SDK`, `KEYSTORE`).

Unit tests (Logic): compile `src/.../Logic.java` + `test/.../LogicTest.java`
with JUnit 4 and run `org.junit.runner.JUnitCore app.lunadrive.launcher.LogicTest`.

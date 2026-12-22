<p align="center">
  <img src="docs/banner.png" alt="Smart Dive — Talk to your phone. Watch the cursor do it." width="100%">
</p>

<h1 align="center">Smart Dive</h1>

<p align="center">
  <a href="https://github.com/rahuluproi-netizen/SmartDive/releases/latest"><img src="https://img.shields.io/github/v/release/rahuluproi-netizen/SmartDive" alt="Release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue.svg" alt="License: MIT"></a>
  <img src="https://img.shields.io/badge/Android-13%2B%20(API%2033)-3DDC84" alt="Android 13+ (API 33)">
  <img src="https://img.shields.io/badge/Kotlin-2.3-7F52FF" alt="Kotlin 2.3">
</p>

Talk to your phone and watch the cursor do it. Smart Dive is a voice
phone-control app for Android: say what you want in English, Hindi, Hinglish or
Bhojpuri, and it opens apps, taps, types, scrolls and changes settings
for you, with the cursor gliding to the real target before every action.

It is free and dead-simple: install, paste your own free Gemini API key
(from [Google AI Studio](https://aistudio.google.com/apikey)), allow the
permissions, and tap **Start Gemini Live**. No account, no sign-in, no
server of ours — your key is encrypted on your phone and talks only to
Google.

<p align="center">
  <img src="docs/cursor-demo.gif" alt="Smart Dive cursor gliding to tap the Start button" width="480">
  <br>
  <sub>Cursor motion preview — Smart Dive glides to the target before tapping.</sub>
</p>

## Install

1. Download `SmartDive.apk` from the [latest release](https://github.com/rahuluproi-netizen/SmartDive/releases/latest) and verify its SHA-256 checksum if desired.
2. Install the APK on Android 13 or newer (API 33+).
3. Open Smart Dive and follow the 3-step setup: paste your Gemini API key, grant permissions (Accessibility, Microphone, Notifications), and tap **Start Gemini Live**.

## How it works

- **Gemini Live** (realtime voice + optional Live Screen frames) is the
  brain, using your key. Tools run on the phone through the accessibility
  service with window guards: password fields, permission dialogs, the
  package installer and the lock screen are blocked.
- **Local voice** handles quick commands instantly on-device (open app,
  home/back, volume/brightness via the shade, quick-settings tiles,
  notifications, scroll, click by text, type, clipboard paste) and
  answers honestly when it cannot do something.
- **Self-learning**: say "wrong tap" after a mistake and Smart Dive
  records a correction rule you can review, disable or delete in
  Learning & stats. Risky actions are logged only, never auto-learned.
- Sessions are started by you and end after 60 minutes, on stop
  (app/tile/widget/notification), or when the phone locks.

## Project structure

```text
app/src/main/java/inc/fun/joyride/   UI, Gemini Live client, voice commands, learning, keystore
app/src/test/java/inc/fun/joyride/   JVM unit tests (JUnit 4)
kernel/service/src/                  Accessibility service, cursor overlays, gestures & window guards
build-apk.sh                         Offline/manual APK build script (kotlinc + aapt2 + d8)
run-tests.sh                         Offline/manual unit test runner (kotlinc + JUnit)
```

## Privacy

No account and no Smart Dive server. Microphone audio and (only while
Live Screen is on, with your consent each session) screen frames go to
Google Gemini with your key. Your key stays Keystore-encrypted on the
phone. Learning records, memory notes and routines stay in private app
storage; backup is off. Free-tier Gemini data may be used by Google to
improve its products, under Google's terms for your key.

See [SECURITY.md](SECURITY.md) for reporting vulnerabilities or key-handling details.

## Build & test

- **Gradle (standard):** `./gradlew assembleDebug` (JDK 21+, Android SDK 37).
- **Manual build (no Gradle downloads):** `bash build-apk.sh` using
  `kotlinc` + `aapt2` + `d8` from a local Android SDK 37 install. It writes
  `../files/SmartDive.apk`. Set `KEYSTORE` + `KEYSTORE_PASS_FILE` in the
  environment for release signing; otherwise a debug keystore is used.
- **Unit tests:** `bash run-tests.sh` (`kotlinc` + JUnit).

Package: `inc.fun.smartdive.app`, version `0.8.1-public` (versionCode `21`).

## Contributing

Bug reports and pull requests are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md).

## Credits

Smart Dive is a fork of [fundotinc/joyride](https://github.com/fundotinc/joyride)
by fun.inc, used under the MIT License (see [LICENSE](LICENSE)). The cursor,
accessibility hands and window guards come from that project; the
Gemini brain, local voice, learning and setup are new. Not affiliated
with Google or fun.inc.

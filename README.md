<p align="center">
  <img src="docs/banner.png" alt="Smart Dive — Talk to your phone. Watch the cursor do it." width="100%">
</p>

<h1 align="center">Smart Dive</h1>

<p align="center">
  <a href="https://github.com/rahuluproi-netizen/SmartDive/releases/latest"><img src="https://img.shields.io/github/v/release/rahuluproi-netizen/SmartDive" alt="Release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue.svg" alt="License: MIT"></a>
  <img src="https://img.shields.io/badge/Android-13%2B%20(API%2033)-3DDC84" alt="Android 13+ (API 33)">
  <img src="https://img.shields.io/badge/APK-~1.2%20MB-orange" alt="APK size ~1.2 MB">
  <img src="https://img.shields.io/badge/Kotlin-2.3-7F52FF" alt="Kotlin 2.3">
</p>

Talk to your phone and watch the cursor do it. Smart Dive is a voice
phone-control app for Android: say what you want in English, Hindi, Hinglish or
Bhojpuri, and it opens apps, taps, types, scrolls and changes settings
for you, with the cursor gliding to the real target before every action.

> **Only ~1.2 MB.** No bundled AI model, no WebRTC, no heavy libraries — the
> brain runs in the cloud with your own free Gemini API key
> (from [Google AI Studio](https://aistudio.google.com/apikey)), and the phone
> just listens, sees and taps. No subscription, no account, no server of ours.

<p align="center">
  <img src="docs/cursor-demo.gif" alt="Smart Dive cursor gliding to tap the Start button" width="480">
  <br>
  <sub>Cursor motion preview — Smart Dive glides to the target before tapping.</sub>
</p>

## Install

1. Download `SmartDive.apk` (~1.2 MB) from the [latest release](https://github.com/rahuluproi-netizen/SmartDive/releases/latest) and verify its SHA-256 checksum if desired.
2. Install the APK on Android 13 or newer (API 33+).
3. Paste your free Gemini API key (the app links you to Google AI Studio to get one). Your key is encrypted on your phone and sent only to Google.
4. Grant Accessibility, Display over other apps, Microphone and Notifications — then just talk.

## How it works

- **Complex tasks (Planner → Executor → Verifier)**: multi-step goals
  ("WhatsApp par Aman ko photo bhejo", "Settings me jaake battery percentage
  on karo") are broken into steps, executed with the cursor, and verified
  after each step. Two-eyes screen understanding combines a numbered
  accessibility-tree element index with screenshot grounding. Failed steps
  retry, then replan, then ask you. Sending, deleting and paying always ask
  for confirmation first; password and OTP screens are never touched.
- **Skills**: save any finished task by voice ("isko morning routine naam se
  save karo", "save this as morning routine") or from the Task log, and run
  it later with one line. Skills reuse cached plans after live-screen
  revalidation and re-plan whenever the UI changes.
- **App maps**: successful taps remember element locations per app on-device
  (labels + relative positions only, never message content), verified live
  before reuse and clearable anytime in settings.
- **Scheduled tasks**: "kal 9 baje ...", "har raat 10 baje brightness kam
  karo", "tomorrow 9 am ..." — uses exact alarms when Android allows with
  honest inexact fallback, survives reboot, and still confirms before
  anything risky.
- **Gemini Live & local voice**: realtime voice (+ optional Live Screen
  frames) for open-ended help; simple commands ("open WhatsApp", "wifi on
  karo") run instantly on-device with no cloud call.
- **Fast & lightweight**: event-driven waits replace fixed sleeps, repeat
  tasks reuse cached plans, parallel tree + screenshot capture, distance-scaled
  cursor glide, instant spoken acknowledgement, and per-task timing in the
  Task log.
- **Push-to-talk, no always-on mic**: Quick Settings tile, home-screen widget,
  app shortcut and Mic button start bounded listening only while **Listening**
  is shown on screen. Off by default.
- **Self-learning**: say "wrong tap" after a mistake to record a correction
  rule you can review, disable or delete in Learning & stats.
- Sessions are started by you and end after 60 minutes, on stop
  (app/tile/widget/notification), or when the phone locks.

## Project structure

```text
app/src/main/java/inc/fun/joyride/   UI, Gemini Live, task engine, skills, app maps, schedules, keystore
app/src/test/java/inc/fun/joyride/   JVM unit tests (JUnit 4 — 179 tests)
kernel/service/src/                  Accessibility service, cursor overlays, gestures & window guards
docs/                                README banner and cursor preview GIF
build-apk.sh                         Offline/manual APK build script (kotlinc + aapt2 + d8)
run-tests.sh                         Offline/manual unit test runner (kotlinc + JUnit)
```

## Privacy & security

No account and no Smart Dive server. Your voice and screen go only to Google's
Gemini API using your key; your key stays Keystore-encrypted on the phone.
Skills, app maps, schedules, learning records and crash logs stay on your
device, and backup is disabled. Free-tier Gemini data may be used by Google to
improve its products, under Google's terms for your key.

See [PRIVACY.md](PRIVACY.md) for the full privacy policy and [SECURITY.md](SECURITY.md) for security details and vulnerability reporting.

## Build & test

- **Gradle (standard):** `./gradlew assembleDebug` (JDK 21+, Android SDK 37).
- **Manual build (no Gradle downloads):** `bash build-apk.sh` using
  `kotlinc` + `aapt2` + `d8` from a local Android SDK 37 install. It writes
  `../files/SmartDive.apk`. Set `KEYSTORE` + `KEYSTORE_PASS_FILE` in the
  environment for release signing; otherwise a debug keystore is used.
- **Unit tests:** `bash run-tests.sh` (`kotlinc` + JUnit).

Package: `inc.fun.smartdive.app`, version `0.10.1-public` (versionCode `24`).

## Contributing

Bug reports and pull requests are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md).

## Credits

Smart Dive is a fork of [fundotinc/joyride](https://github.com/fundotinc/joyride)
by fun.inc, used under the MIT License (see [LICENSE](LICENSE)). The cursor,
accessibility hands and window guards come from that project; the
Gemini brain, task engine, skills, app maps, schedules, local voice, learning
and setup are new. Not affiliated with Google or fun.inc.

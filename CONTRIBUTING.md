# Contributing

Thanks for taking an interest in Smart Dive!

## Local setup

- **JDK 21+** and **Android SDK 37** (minimum supported device: Android 13 / API 33)
- Build with `./gradlew assembleDebug` (or `bash build-apk.sh` for offline SDK builds)
- Run unit tests with `./gradlew test` (or `bash run-tests.sh`)

## Pull requests

1. Keep changes focused and include unit tests under `app/src/test/` when changing logic.
2. Never commit API keys, signing keystores, local SDK paths, or built APKs.
3. Make sure you do not weaken accessibility window guards (password fields, permission dialogs, package installer, lock screen).
4. Explain what you tested and on which Android version / device.

## Credits

This project is a fork of [fundotinc/joyride](https://github.com/fundotinc/joyride) under the MIT License. Please preserve existing license headers and attribution.

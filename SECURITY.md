# Security Policy

## API keys & secrets

- Smart Dive does **not** ship with any embedded API key or backend credentials.
- Each user provides their own Gemini API key during setup. It is stored encrypted in Android Keystore (AES-256-GCM) via `GeminiKeyStore.kt` and sent only to Google's Gemini endpoints.
- Please never commit API keys, keystores (`*.jks`, `*.keystore`), password files, or APK signing secrets to issues or pull requests.

## Built-in safety guards

- Password fields, permission dialogs, the package installer, and the lock screen are blocked by the accessibility window guards.
- Backup (`allowBackup`) and cleartext HTTP traffic (`usesCleartextTraffic`) are disabled.
- Sessions end after 60 minutes, on manual stop, or when the device locks.

## Reporting a vulnerability

If you discover a security issue, please avoid posting exploit details or secrets in a public issue. Open a minimal issue describing the area affected or report it privately using GitHub's Security Advisories tab on this repository (when enabled).

# Changelog

## v0.8.1-public — overlay permission fix

- Fixed "Display over other apps": the manifest was missing
  `SYSTEM_ALERT_WINDOW`, so Android did not list Smart Dive on the
  overlay-permission screen and the permission could never be granted.
  Declared now; the checklist row already deep-links to Smart Dive's own
  overlay page (`ACTION_MANAGE_OVERLAY_PERMISSION` + package Uri).

## v0.8.0-public — first public release

- Smart Dive: install, paste a free Gemini API key, allow permissions,
  tap Start Gemini Live. Three-step first-run setup with live permission
  checklist and real key validation against Google.
- Gemini Live realtime voice (English/Hindi/Hinglish/Bhojpuri, replies in
  your language) with phone tools: open app, click by text, type,
  clipboard paste, scroll, back/home, volume/brightness via the shade,
  quick-settings tiles, dismiss notifications, Live Screen frames.
- Local voice quick commands with honest failure replies.
- Self-learning corrections, teach guides, learning stats, 60-minute
  sessions, local crash capture.
- No account, no server, no baked-in secrets. Your key is
  Keystore-encrypted on your phone and sent only to Google.
- Fork of fundotinc/joyride (MIT); cursor asset unchanged.

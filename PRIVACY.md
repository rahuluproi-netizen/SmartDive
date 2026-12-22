# Smart Dive — Privacy Policy

Last updated: 22 December 2026

Smart Dive is a voice-controlled Android assistant. You bring your own free
Google Gemini API key; the app has no accounts and no servers of its own.

## What the app accesses, and when

- **Microphone** — only while a session you started is running, so it can
  hear your commands.
- **Screen content** — only while a session is running. The accessibility
  service reads the focused window (text, buttons, sliders) and, if you turn
  on Live Screen, captures screen frames, so the assistant can see what to
  tap. Password fields, permission dialogs and the package installer are
  blocked from control.
- **Your Gemini API key** — stored encrypted on your phone (Android
  Keystore). It is sent only to Google's Gemini API, as the credential for
  your own requests. It is never logged or sent anywhere else.

## Where data goes

During a session, your voice, transcripts and (with Live Screen) screen
frames are sent to **Google Gemini** using your API key. For
complex-task planning, your goal text and a compact list of visible
screen element labels (and, when the screen is sparse, a screenshot)
are also sent to Google Gemini with your key so it can plan and verify
steps. Task traces (goal and step titles only) stay on your phone. under Google's
terms and privacy policy for the Gemini API. On the free tier, Google may
use submitted content to improve its products — check Google's current
Gemini API terms before use. Smart Dive itself collects nothing: there is
no analytics, no advertising, no tracking, and no developer server.

## What stays on your phone

Settings, transcripts, learned corrections, usage stats and local crash
records are stored only on your device. Crash records are never uploaded;
they are shown in the app so you can share them if you choose.

## Permissions

Accessibility (see and tap on screen during a session), display over other
apps (the cursor), microphone (voice), notifications (session status and
stop button). Sessions end automatically after 60 minutes, and you can
stop control any time from the app, the Quick Settings tile, or the session
notification.

## Your responsibility

Smart Dive performs taps and typing you ask for. Review actions before
confirming anything destructive, financial or irreversible — the app asks
for confirmation, but the final decision is yours.

## Contact

Questions: open an issue in the project repository.

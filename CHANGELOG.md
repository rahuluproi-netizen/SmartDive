# Changelog

## v0.10.1-public — speed pass

- Fewer cloud calls: happy path is one planner call total, zero
  per-step model calls. Model verification only for truly
  inconclusive visual steps (max 2/task); deterministic steps
  (volume/brightness/QS/back/home/scroll) verify locally.
- Plan cache: a fully successful plan is cached by normalized
  goal + foreground app (and by skill name), revalidated against
  the live screen before reuse, invalidated on failure, 30-min
  TTL. Simple 1-2 step goals the local parser understands
  ("whatsapp kholo", "wifi on karo", two joined commands) run
  with no planner call at all — and no Gemini key needed.
- Event-driven waits: step settle wakes on accessibility
  window/content events with a ~70ms poll fallback and returns
  as soon as the expected package/text appears, replacing fixed
  650/800ms sleeps (ceilings preserved, cancel responsive).
  QS-tile verify, find-click, panel open and wait_for likewise.
- No 1500ms task-start delay: tasks/skills/Gemini start the
  moment the session executor is wired (50ms poll). Cursor glide
  is distance-scaled with a lower cap (90-260ms, was 220-420ms);
  tap still lands on arrival, cursor character unchanged.
- Parallel tree + grounding screenshot (read-only observation
  path bypasses the dispatch lock); step 1 reuses the planning
  observation. Smaller payloads: capped/prioritized element
  index (48), smaller verify screenshots, trimmed prompts,
  1024-token planner budget.
- Instant spoken ack + progress card + step titles; Task log now
  records timing (plan ms, per-step ms, verify ms, total, cache
  hit/miss, planner/verify call counts; no screen content).
- Gemini Live keeps a fresh resumption handle across stop/start
  (warm resume), faster reconnect backoff and frame polling.
- Safety unchanged: risky-step confirmation, window guards,
  bounded retry/replan, cancel. 179 unit tests pass (18 new).

## v0.10.0-public — skills, app maps, schedules (Phase 2)

- Skills: save a successful task by voice ("isko morning routine naam
  se save karo", "save this as night mode") or from the Task log;
  Skills screen lists/runs/renames/deletes; "morning routine chalao"
  re-runs by name. A skill stores goal + step titles + app hints and
  re-plans on the current screen (no fixed coordinates); risky steps
  still confirm.
- App maps: successful taps teach on-device element locations per app
  (label/description/view-id + relative bounds + screen signature,
  success count, last seen; capped with LRU eviction). The executor
  consults the map first, verifies the element still matches on the
  live screen before tapping fresh coordinates, and forgets moved
  spots. No message/screen content is stored; count + clear live in
  Learned data & voice settings.
- Screen speed: adaptive Live Screen frame policy (fast while a task
  runs or the screen changes, slow when idle, changed-frame-only JPEG
  encode with heartbeat), icon-only element scoring via content
  description/view-id/geometry, sparse-tree screenshot grounding with
  element labels.
- Scheduled tasks: local Hinglish/Hindi/English parser ("kal 9 baje
  ...", "har raat 10 baje brightness kam karo", "tomorrow 9 am",
  "every night"), AlarmManager exact alarms when allowed with honest
  inexact fallback, scheduled list + cancel, notification at fire
  time, run through the task engine (never auto-send), boot
  reschedule and missed-task handling.
- Wake word: deliberately no always-on "Hey Smart Dive" — Android
  speech recognition is a bounded-session recognizer, not a wake-word
  engine, so a restart loop would drain battery, hold the mic open
  and still miss/false-fire. Push-to-talk instead: Quick Settings
  tile, home-screen widget, app shortcut and Mic button, mic on only
  while Listening is shown, off by default. Explained in settings.
- 161 unit tests pass (12 new Phase-2 tests).

## v0.9.0-public — complex-task engine (Phase 1)

- Planner-executor-verifier loop for multi-step goals ("WhatsApp par
  Aman ko photo bhejo", "Settings me jaake battery percentage on
  karo"): a Gemini planner model (your key, generateContent) breaks
  the goal into steps, the existing dispatch tools execute them with
  the cursor, and each step is verified against the accessibility
  tree (package/text/checked state) before moving on. One retry, one
  replan, then an honest stop — never an infinite loop.
- Two-eyes screen understanding: numbered element index from the
  accessibility tree (label, role, tap center, state); the planner
  picks elements by index/label and taps land on exact bounds.
  Screenshot with numbered element overlay grounds sparse screens.
- Risky steps (send/post/delete/pay) pause for explicit confirmation
  (voice yes/no or in-app buttons) and are never auto-sent.
  Cancellation by voice ("ruk jao"), Stop button, or session end.
- Typed goal composer + task log on the home screen; successful task
  traces stay on-device ("phir se wahi karo" repeats the last one);
  learned correction rules feed the planner.
- Gemini Live gains a complex_task tool; local voice routes
  multi-step goals to the engine, simple commands stay instant.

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

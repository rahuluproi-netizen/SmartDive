package inc.`fun`.joyride

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import inc.`fun`.joyride.skydive.SkydiveGesture
import inc.`fun`.joyride.skydive.SkydiveOverlays
import inc.`fun`.joyride.skydive.SkydiveWindows
import org.json.JSONObject

/**
 * One user-started Smart Dive session. Owns the cursor overlay and the
 * screen generation counter; Gemini Live and local voice dispatch through
 * it. There is no server of ours — the session is fully local apart from the user's
 * own Gemini connection. Ends on stop (app, tile, widget, notification),
 * screen lock, accessibility disconnect, or after 60 minutes.
 */
class ClaudeForeground : Service() {
    companion object {
        @Volatile var active: ClaudeForeground? = null
            private set
        @Volatile var liveActive: Boolean = false
        @Volatile var sessionEndsAt: Long = 0
        private val listeners = mutableSetOf<() -> Unit>()
        internal const val SESSION_MS = 60 * 60 * 1000L

        fun addListener(listener: () -> Unit) { synchronized(listeners) { listeners.add(listener) } }
        fun removeListener(listener: () -> Unit) { synchronized(listeners) { listeners.remove(listener) } }
        fun notifyChanged() {
            val copy = synchronized(listeners) { listeners.toList() }
            Handler(Looper.getMainLooper()).post { copy.forEach { runCatching { it() } } }
        }

        fun start(context: Context, stay: Boolean = false) {
            // Background-start restrictions must not crash the caller
            // (tile/widget); the session simply does not start.
            runCatching {
                context.startForegroundService(
                    Intent(context, ClaudeForeground::class.java)
                        .putExtra("stay", stay))
            }.onFailure {
                Log.w("SmartDive",
                    "action: session_start_rejected " +
                        it.javaClass.simpleName)
            }
        }

        /** Start (or upgrade) a session with user-consented Live Screen. */
        fun startLive(context: Context, resultCode: Int, data: Intent) {
            runCatching {
                context.startForegroundService(
                    Intent(context, ClaudeForeground::class.java)
                        .putExtra("stay", true)
                        .putExtra("live_result_code", resultCode)
                        .putExtra("live_data", data))
            }.onFailure {
                Log.w("SmartDive",
                    "action: live_start_rejected " + it.javaClass.simpleName)
            }
        }

        fun stop(context: Context) {
            // Never startService just to stop: from the background that
            // throws, and a non-active service has nothing to end.
            val session = active
            if (session != null) session.end()
            else runCatching {
                context.stopService(
                    Intent(context, ClaudeForeground::class.java))
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var ax: SkydiveWindows
    private val screen = Rect()
    private var overlays: SkydiveOverlays? = null
    private var gesture: SkydiveGesture? = null
    private var commands: ClaudeCommands? = null
    private var live: LiveScreen? = null
    @Volatile private var safetyPaused = false
    @Volatile private var sessionStartedAt = 0L
    private var targetKey: String? = null
    @Volatile private var generation = 0L
    /** Current foreground-service type, so a re-start while active can
     *  re-assert startForeground with the same type (FGS contract). */
    @Volatile private var fgsType =
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
    private val endLock = Any()
    private var ended = false
    private val deadline = Runnable {
        end(getString(R.string.pill_timeout), timedOut = true)
    }
    private val locked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = end("Screen locked")
    }

    override fun onCreate() {
        CrashCapture.install(this)
        super.onCreate()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * startForegroundService contract: startForeground MUST be called
     * promptly on every start, even on error paths — otherwise Android
     * kills the app (ForegroundServiceDidNotStartInTimeException).
     * Falls back to specialUse-only if a typed start is rejected
     * (e.g. microphone/mediaProjection permission state changed).
     */
    private fun goForeground(note: Notification, type: Int): Boolean {
        val first = runCatching { startForeground(1, note, type) }
        if (first.isSuccess) return true
        val fallback = runCatching {
            startForeground(1, note,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }
        if (fallback.isFailure) {
            (fallback.exceptionOrNull() ?: first.exceptionOrNull())
                ?.let { CrashCapture.record(this, it) }
            Toast.makeText(this,
                "Session could not start on this phone. Try again.",
                Toast.LENGTH_LONG).show()
        }
        return fallback.isSuccess
    }

    private fun sessionNotification(text: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(NotificationChannel(
            "session", getString(R.string.app_name),
            NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0,
            Intent(this, javaClass).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "session")
            .setSmallIcon(R.drawable.notification_cursor)
            .setContentTitle(getString(R.string.session_active))
            .setContentText(text)
            .setContentIntent(stop).setOngoing(true).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            end()
            stopSelf()
            return START_NOT_STICKY
        }
        if (active != null) {
            // startForegroundService was called again: Android requires
            // startForeground promptly on every such start, even when a
            // session is already running, or it kills the app.
            goForeground(sessionNotification(
                "Smart Dive can control this phone. Tap to stop."), fgsType)
            val liveData = intent?.getParcelableExtra("live_data", Intent::class.java)
            if (liveData != null) {
                attachLive(intent.getIntExtra("live_result_code", 0), liveData)
            }
            return START_NOT_STICKY
        }
        val access = SkydiveWindows.instance
        if (access == null) {
            // Must call startForeground before stopSelf (see goForeground).
            goForeground(sessionNotification(
                "Turn on Smart Dive Controls in Accessibility first"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            Toast.makeText(this,
                "Turn on Smart Dive Controls in Accessibility first",
                Toast.LENGTH_LONG).show()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        ax = access
        runCatching { ax.dismissEndAlert() }
        val note = sessionNotification(
            "Smart Dive can control this phone. Tap to stop.")
        val liveData0 = intent?.getParcelableExtra("live_data", Intent::class.java)
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (liveData0 != null) {
            type = type or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        // Gemini Live streams the mic from this service; declare the
        // microphone type up front when permission is already granted.
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        fgsType = type
        ended = false
        if (!goForeground(note, type)) {
            stopSelf()
            return START_NOT_STICKY
        }
        active = this
        sessionStartedAt = System.currentTimeMillis()
        sessionEndsAt = sessionStartedAt + SESSION_MS
        registerReceiver(locked, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        try {
            screen.set(ax.getSystemService(WindowManager::class.java)
                ?.maximumWindowMetrics?.bounds ?: Rect())
            val overlay = SkydiveOverlays(ax, 6500).also { overlays = it }
            val gestures = SkydiveGesture(ax, screen, overlay, 10_000).also { gesture = it }
            val executor = ClaudeCommands(this, ax, gestures, overlay, screen,
                generation = { generation },
                hooks = object : SessionHooks {
                    override fun safetyPaused() = safetyPaused
                    override fun setSafetyPaused(paused: Boolean) {
                        safetyPaused = paused
                        if (paused) {
                            gesture?.cancel()
                            main.post { overlays?.cursorState(
                                CursorMode.SAFETY, "Safety hold") }
                        }
                        notifyChanged()
                    }
                    override fun stopSession() { end("Session stopped") }
                    override fun liveFrame() = live?.latestJson()
                    override fun liveStats() = live?.statsJson() ?: JSONObject()
                        .put("live_screen_active", false)
                        .put("live_frames_buffered", 0)
                        .put("live_frames_total", 0)
                        .put("live_frames_changed", 0)
                        .put("live_screen_error", "")
                        .put("live_frame_age_ms", -1)
                    override fun stopLiveScreen(): Boolean {
                        val was = live?.active == true
                        live?.stop()
                        liveActive = false
                        notifyChanged()
                        return was
                    }
                    override fun sessionState(): JSONObject {
                        val out = JSONObject()
                            .put("safety_paused", safetyPaused)
                            .put("session_started_at", sessionStartedAt)
                            .put("session_remaining_ms",
                                (SESSION_MS - (System.currentTimeMillis() -
                                    sessionStartedAt)).coerceAtLeast(0))
                        val stats = liveStats()
                        for (key in stats.keys()) out.put(key, stats.get(key))
                        return out
                    }
                }).also { commands = it }
            Voice.executor = { command -> executor.execute(command) }
            GeminiLive.executor = { command -> executor.execute(command) }
            TaskEngine.executor = { command -> executor.execute(command) }
            TaskEngine.observeExecutor = { command ->
                executor.executeObservation(command) }
            GeminiLive.frameProvider = { live?.latestFrame() }
            observe()
            if (liveData0 != null) {
                attachLive(intent.getIntExtra("live_result_code", 0), liveData0)
            }
            // Start from the launcher so the first observation is a known
            // screen, not this app's guarded window. Voice/UI starts stay put.
            if (intent?.getBooleanExtra("stay", false) != true) {
                ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            }
            // Session is live immediately: local voice and Gemini Live
            // dispatch through the executor wired above. No server gate.
            main.post { if (active === this) overlays?.connected(false) }
            main.postDelayed(deadline, SESSION_MS)
            StartWidget.refresh(this)
            notifyChanged()
            Log.i("SmartDive", "action: session_started")
        } catch (e: Exception) {
            CrashCapture.record(this, e)
            Log.w("SmartDive", "Session start failed", e)
            end("Could not start Smart Dive. Check app control and try again.")
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (active === this) observe()
    }

    private fun attachLive(resultCode: Int, data: Intent) {
        // Android 14+: must already be a mediaProjection FGS before
        // getMediaProjection()/createVirtualDisplay().
        val note = sessionNotification(
            "Live Screen ON — frames stream to Gemini. Tap to stop.")
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (!goForeground(note, type)) {
            Toast.makeText(this,
                "Live Screen could not start on this phone.",
                Toast.LENGTH_LONG).show()
            return
        }
        fgsType = type
        // Re-attaching must not leak the previous projection/display.
        live?.stop()
        live = null
        val screenCapture = LiveScreen(this, generation = { generation }) { reason ->
            main.post {
                Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
                notifyChanged()
            }
        }.also { live = it }
        liveActive = screenCapture.start(resultCode, data)
        if (!liveActive) {
            Toast.makeText(this,
                "Live Screen failed: " + screenCapture.lastError,
                Toast.LENGTH_LONG).show()
        }
        notifyChanged()
    }

    fun executeLocal(command: JSONObject): JSONObject =
        commands?.execute(command)
            ?: JSONObject().put("ok", false).put("error", "No active session")

    /** Track the focused window; any change retires older observations. */
    fun observe() {
        if (active !== this) return
        val bounds = ax.getSystemService(WindowManager::class.java)
            ?.maximumWindowMetrics?.bounds ?: return
        val resized = bounds != screen
        if (resized) screen.set(bounds)
        val target = runCatching { ax.target() }.getOrNull()
        val key = target?.let { "${it.id}:${it.app}:${it.keyboard}" } ?: "guarded"
        if (!resized && key == targetKey) return
        targetKey = key
        generation++
        gesture?.cancel()
        overlays?.targetChanged(target != null)
    }

    /** The user touched the screen: pending AI input is stale immediately. */
    fun interruptInput() {
        if (active !== this) return
        generation++
        gesture?.cancel()
    }

    fun end(reason: String? = null, timedOut: Boolean = false) {
        // Dispatch threads call this via stopSession; Toast/overlay/
        // stopForeground work belongs on the main thread (a Toast off a
        // Looper thread throws and would strand the foreground service).
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { end(reason, timedOut) }
            return
        }
        synchronized(endLock) {
            if (ended || active !== this) return
            ended = true
        }
        active = null
        liveActive = false
        sessionEndsAt = 0
        generation++
        main.removeCallbacks(deadline)
        gesture?.cancel()
        runCatching { unregisterReceiver(locked) }
        live?.stop()
        live = null
        TaskEngine.cancel("Session ended")
        TaskEngine.executor = null
        TaskEngine.observeExecutor = null
        Voice.executor = null
        Voice.stopListening()
        GeminiLive.stop()
        GeminiLive.executor = null
        GeminiLive.frameProvider = null
        commands = null
        ax.clearBinding()
        val pillShown = try {
            timedOut && reason != null && overlays?.showEndPill(reason) == true
        } catch (e: RuntimeException) {
            Log.w("SmartDive", "Could not show timeout message", e)
            false
        }
        if (!pillShown) overlays?.close()
        overlays = null
        gesture = null
        StartWidget.refresh(this)
        notifyChanged()
        if (reason != null && !pillShown) {
            Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
        }
        Log.i("SmartDive", "action: session_ended timed_out=$timedOut")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        end()
        super.onDestroy()
    }
}

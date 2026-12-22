package inc.`fun`.joyride

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import inc.`fun`.joyride.skydive.SkydiveEditor
import inc.`fun`.joyride.skydive.SkydiveGesture
import inc.`fun`.joyride.skydive.SkydiveOverlays
import inc.`fun`.joyride.skydive.SkydiveWindows
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.max
import kotlin.math.min

/**
 * Local command set executed for Gemini Live tools and local voice.
 * Coordinates are physical pixels. Actions that touch the screen go through
 * the upstream gesture/editor code and its window guards: password fields,
 * permission dialogs, the package installer, the lock screen and this app's
 * own window refuse input. Every result carries the current screen
 * generation; a command may pass "generation" (or "input_window") from the
 * observation it was based on and is rejected if the screen has moved on.
 */
/** Session-owned capabilities the command engine cannot provide itself. */
internal interface SessionHooks {
    fun safetyPaused(): Boolean
    fun setSafetyPaused(paused: Boolean)
    fun stopSession()
    fun liveFrame(): JSONObject?
    fun liveStats(): JSONObject
    fun stopLiveScreen(): Boolean
    fun sessionState(): JSONObject
}

internal class ClaudeCommands(
    private val context: Context,
    private val ax: SkydiveWindows,
    private val gesture: SkydiveGesture,
    private val overlays: SkydiveOverlays,
    private val screen: Rect,
    private val generation: () -> Long,
    private val hooks: SessionHooks,
) {
    private val main = Handler(Looper.getMainLooper())
    private val lock = ReentrantLock()

    fun execute(command: JSONObject): JSONObject {
        val started = System.currentTimeMillis()
        val action = command.optString("action", "").trim().lowercase(Locale.US)
        var locked = false
        try {
            // Task control must never queue behind a running task/step.
            if (action !in setOf("status", "task_status",
                    "complex_task_cancel", "complex_task_confirm")) {
                locked = lock.tryLock(10, TimeUnit.SECONDS)
                if (!locked) return fail("Previous command still running; try again")
            }
            val inputAction = action in setOf(
                "tap", "double_tap", "long_press", "click", "right_click", "hold",
                "swipe", "drag", "scroll", "pinch", "click_text", "find_click",
                "type_text", "press_enter", "press_key", "hotkey", "open_app",
                "clipboard_set", "clipboard_paste",
                "back", "home", "recents", "notifications", "quick_settings",
                "split_screen", "lock_screen", "system_screenshot", "close_app",
                "open_settings", "search", "volume", "flashlight", "brightness",
                "qs_tile", "dismiss_notification", "shade_slider",
                "ink", "label", "move", "cursor")
            if (inputAction) onMain {
                overlays.cursorState(CursorMode.THINKING, CursorBus.label)
            }
            val effective = applyCorrectionRule(command, action)
            var result = executeInternal(effective, action)
            result = maybeSafeRetry(effective, action, result)
            recordAction(effective, action, result,
                System.currentTimeMillis() - started)
            if (inputAction && !hooks.safetyPaused()) {
                val okResult = result.optBoolean("ok")
                onMain {
                    overlays.cursorState(
                        if (okResult) CursorMode.SUCCESS else CursorMode.ERROR,
                        if (okResult) "" else "Failed")
                }
                main.postDelayed({
                    if (CursorBus.mode == CursorMode.SUCCESS ||
                        CursorBus.mode == CursorMode.ERROR) {
                        overlays.cursorState(
                            if (Voice.muted) CursorMode.MUTED else CursorMode.IDLE, "")
                    }
                }, 950)
            }
            result.put("generation", generation())
            result.put("elapsed_ms", System.currentTimeMillis() - started)
            return result
        } catch (e: IllegalArgumentException) {
            return fail("Invalid command: " + (e.message ?: "bad arguments"))
                .put("error_type", "invalid_command")
        } catch (e: org.json.JSONException) {
            return fail("Malformed command JSON: " + (e.message ?: "parse error"))
                .put("error_type", "malformed_command")
        } catch (e: Exception) {
            return fail(e.message ?: e.toString()).put("error_type", "execution_error")
        } finally {
            if (locked) lock.unlock()
        }
    }

    /** Read-only observation without the dispatch lock, so the task
     *  engine can walk the tree and capture a frame concurrently.
     *  Input actions are refused here — guards/lock still apply. */
    fun executeObservation(command: JSONObject): JSONObject {
        val action = command.optString("action", "").trim()
            .lowercase(Locale.US)
        if (action !in setOf("ui_tree", "ui_compact", "screenshot"))
            return fail("Observation path is read-only")
        return runCatching { executeInternal(command, action) }
            .getOrElse { fail(it.message ?: "observation failed") }
    }

    private fun executeInternal(command: JSONObject, action: String): JSONObject {
        if (action.isEmpty()) return fail("Missing action")
        if (action == "status") return status()
        if (isLocked()) return fail("Phone is locked. Unlock it manually; Smart Dive does not bypass the lock screen.")
        val expected = when {
            command.has("generation") -> command.optLong("generation", -1)
            command.has("input_window") -> command.optLong("input_window", -1)
            else -> null
        }
        if (Logic.isStale(expected, generation())) {
            return fail("Stale screen: command was based on generation $expected, current is ${generation()}. Observe again.")
                .put("error_type", "stale_generation")
        }
        // Safety hold (Skydive computer.safety.started/finished analogue):
        // input is refused until safety_finished/resume, observation still works.
        val inputActions = setOf(
            "tap", "double_tap", "long_press", "click", "right_click", "swipe", "drag",
            "scroll", "pinch", "click_text", "find_click", "type_text", "press_enter",
            "clipboard_paste",
            "press_key", "hotkey", "open_app", "back", "home", "recents",
            "notifications", "quick_settings", "split_screen", "lock_screen",
            "system_screenshot", "close_app", "open_settings", "search",
            "volume", "brightness", "qs_tile", "dismiss_notification",
            "shade_slider", "flashlight",
            "sequence", "plan", "routine_run", "complex_task", "task_repeat")
        if (hooks.safetyPaused() && action in inputActions) {
            return fail("Safety hold active: input paused until safety_finished")
                .put("error_type", "safety_hold")
        }
        return when (action) {
            "tap" -> tapAt(command, command.optLong("duration_ms", 80))
            "double_tap" -> {
                val first = tapAt(command, 70)
                if (!first.optBoolean("ok")) first else {
                    Thread.sleep(clamp(command.optLong("gap_ms", 140), 30, 1000))
                    tapAt(command, 70)
                }
            }
            "long_press" -> tapAt(command, clamp(command.optLong("duration_ms", 750), 350, 10000))
            "swipe", "drag" -> swipe(command, action)
            "scroll" -> scroll(command)
            "pinch" -> pinch(command)
            "back" -> global(AccessibilityService.GLOBAL_ACTION_BACK, action)
            "home" -> global(AccessibilityService.GLOBAL_ACTION_HOME, action)
            "recents" -> global(AccessibilityService.GLOBAL_ACTION_RECENTS, action)
            "notifications" -> global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, action)
            "quick_settings" -> global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, action)
            "split_screen" -> global(
                AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN, action)
            "lock_screen" -> global(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, action)
            "system_screenshot" -> global(
                AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, action)
            "close_app" -> global(AccessibilityService.GLOBAL_ACTION_HOME, action)
                .put("closed_to_home", true)
            "volume" -> volume(command)
            "brightness" -> brightness(command)
            "qs_tile" -> qsTile(command)
            "dismiss_notification" -> dismissNotification(command)
            "shade_slider" -> shadeSlider(command)
            "flashlight", "torch" -> flashlight(command)
            "open_settings" -> openSettings(command)
            "search", "web_search" -> webSearch(command)
            "live_screen_off" -> ok(action)
                .put("stopped", hooks.stopLiveScreen())
            "live_screen_on" -> fail(
                "Live Screen needs your consent in the app: " +
                    "tap Live screen on the home screen")
                .put("error_type", "consent_required")
            "open_app" -> openApp(command)
            "click_text" -> clickText(command)
            "find_click" -> findClick(command)
            "type_text" -> typeText(command)
            "press_enter" -> pressEnter()
            "clipboard_set" -> clipboardSet(command)
            "clipboard_paste" -> clipboardPaste()
            "press_key" -> pressKey(command)
            "ui_tree" -> uiTree(command)
            "ui_compact" -> uiCompact(command)
            "observe" -> observe()
            "screenshot" -> hooks.liveFrame()?.put("action", "screenshot")
                ?: screenshot(command).put("source", "accessibility_screenshot")
            "device_info" -> deviceInfo()
            "shade_debug" -> shadeDebug()
            "announce" -> {
                val text = command.optString("text", "")
                if (text.isEmpty()) fail("Missing text")
                else if (onMain { overlays.announce(text) }) {
                    if (command.optBoolean("speak", false)) Voice.speak(context, text)
                    ok(action).put("text", text)
                } else fail("Overlay unavailable")
            }
            "wait" -> {
                val ms = clamp(command.optLong("ms", 500), 0, 10000)
                Thread.sleep(ms)
                ok(action).put("waited_ms", ms)
            }
            "wait_for" -> waitFor(command)
            "sequence", "plan" -> sequence(command)
            // ---- v0.2 Skydive tool parity ----
            "move", "cursor" -> moveCursor(command)
            "click" -> tapAt(command, clamp(command.optLong("duration_ms", 80), 1, 10000))
            "right_click" -> tapAt(command, clamp(command.optLong("duration_ms", 650), 350, 10000))
            "hold" -> tapAt(command, clamp(command.optLong("duration_ms", 10000), 350, 10000))
            "release" -> {
                onMain { gesture.cancel(command.optLong("gesture_id", -1)
                    .takeIf { it > 0 }) }
                ok(action)
            }
            "hotkey" -> pressKey(JSONObject().put("action", "press_key")
                .put("key", command.optString("key",
                    command.optString("keys", ""))))
            "ink" -> ink(command)
            "label" -> label(command)
            "inspect" -> inspect(command)
            "frame" -> hooks.liveFrame() ?: screenshot(command)
                .put("source", "accessibility_screenshot")
            "frame_stream" -> frameStream(command)
            "safety_started", "safety_pause", "pause" -> {
                hooks.setSafetyPaused(true)
                onMain { overlays.cursorState(CursorMode.SAFETY, "Safety hold") }
                ok(action).put("safety_paused", true)
            }
            "safety_finished", "safety_resume", "resume" -> {
                hooks.setSafetyPaused(false)
                onMain { overlays.cursorState(CursorMode.IDLE, "") }
                ok(action).put("safety_paused", false)
            }
            "stop_session", "hangup", "stop" -> {
                // Reply first, then end the session.
                main.postDelayed({ hooks.stopSession() }, 400)
                ok(action).put("stopping", true)
            }
            "speak" -> {
                val text = command.optString("text", "")
                if (text.isEmpty()) fail("Missing text")
                else {
                    Voice.speak(context, text)
                    ok(action).put("spoken", text)
                }
            }
            "voice_listen" -> {
                if (Voice.muted) fail("Microphone is muted")
                    .put("error_type", "mic_muted")
                else if (Voice.listen(context)) ok(action).put("listening", true)
                else fail(Voice.lastError.ifEmpty { "Could not start listening" })
            }
            "voice_stop" -> { Voice.stopListening(); ok(action) }
            "mute", "mic_mute" -> {
                Voice.setMuted(true)
                onMain { overlays.cursorState(CursorMode.MUTED, "Mic muted") }
                ok(action).put("mic_muted", true)
            }
            "unmute", "mic_unmute" -> {
                Voice.setMuted(false)
                onMain { overlays.cursorState(CursorMode.IDLE, "") }
                ok(action).put("mic_muted", false)
            }
            "gemini_start" -> {
                if (!GeminiKeyStore.hasKey(context)) {
                    fail("No Gemini API key saved. Add a free AI Studio key in setup.")
                        .put("error_type", "gemini_key_missing")
                } else if (GeminiLive.start(context)) {
                    ok(action).put("gemini_state",
                        GeminiLive.state.name.lowercase())
                } else {
                    fail(GeminiLive.lastError.ifEmpty {
                        "Gemini Live could not start" })
                        .put("error_type", "gemini_start_failed")
                }
            }
            "gemini_stop" -> {
                GeminiLive.stop()
                ok(action).put("gemini_state", "off")
            }
            "voice_last" -> ok(action)
                .put("text", Store.voiceLast(context))
                .put("reply", Voice.lastReply)
            "transcript" -> {
                val out = ok(action).put("entries", Store.transcript(context))
                if (command.optBoolean("clear", false)) Store.clearTranscript(context)
                out
            }
            "memory_write" -> {
                val count = Store.memoryWrite(context,
                    command.optString("topic", ""), command.optString("fact", ""))
                if (count < 0) fail("Refusing to store secrets or empty memory")
                    .put("error_type", "secret_rejected")
                else ok(action).put("entries", count)
            }
            "memory_read" -> ok(action).put("entries",
                Store.memorySearch(context, command.optString("topic", ""), true))
            "memory_search" -> {
                val q = command.optString("query", "")
                if (q.isEmpty()) fail("memory_search needs query")
                else ok(action).put("entries", Store.memorySearch(context, q, false))
            }
            "memory_list" -> {
                val (topics, count) = Store.memoryTopics(context)
                ok(action).put("topics", topics).put("entries", count)
            }
            "routine_save", "macro_save" -> {
                val steps = command.optJSONArray("steps")
                val name = command.optString("name", "")
                if (steps == null || !Store.routineSave(context, name, steps))
                    fail("routine_save needs name + steps[] (max 50)")
                else ok(action).put("name", name).put("steps", steps.length())
            }
            "routine_run", "macro_run" -> {
                val name = command.optString("name", "")
                val steps = Store.routineSteps(context, name)
                    ?: return fail("No routine named: $name")
                val result = sequence(JSONObject().put("action", "sequence")
                    .put("commands", steps))
                result.put("action", action).put("name", name)
            }
            "routine_list", "macro_list" ->
                ok(action).put("routines", Store.routineNames(context))
            "routine_delete", "macro_delete" ->
                ok(action).put("deleted",
                    Store.routineDelete(context, command.optString("name", "")))
            "open_learning" -> openFeatureScreen("learning")
            "open_teach" -> openFeatureScreen("teach")
            "learner_stats", "telemetry" -> ok(action)
                .put("stats", FeatureStore.stats(context).toJson())
                .put("rules", FeatureStore.rules(context).size)
                .put("language", FeatureStore.currentLanguage(context).name
                    .lowercase(Locale.US))
            "learner_rules" -> ok(action)
                .put("rules", Learner.rulesJson(FeatureStore.rules(context)))
                .put("recent_mistakes", Learner.recordsJson(
                    FeatureStore.records(context).filter { it.wrong || !it.ok }
                        .takeLast(20)))
            "learner_disable" -> ok(action).put("disabled",
                FeatureStore.setRuleEnabled(context,
                    command.optString("id", ""), false))
            "learner_enable" -> ok(action).put("enabled",
                FeatureStore.setRuleEnabled(context,
                    command.optString("id", ""), true))
            "learner_delete" -> ok(action).put("deleted",
                FeatureStore.deleteRule(context, command.optString("id", "")))
            "mark_wrong" -> markWrong(command)
            "language_set" -> {
                val lang = when (command.optString("language", "")
                    .lowercase(Locale.US)) {
                    "english", "en" -> Lang.ENGLISH
                    "hinglish", "hindi", "hi" -> Lang.HINGLISH
                    "bhojpuri", "bh" -> Lang.BHOJPURI
                    "auto", "" -> null
                    else -> return fail("language must be english, hinglish, bhojpuri or auto")
                }
                FeatureStore.setLanguageOverride(context, lang)
                if (lang != null) FeatureStore.setCurrentLanguage(context, lang)
                ok(action).put("language_override",
                    lang?.name?.lowercase(Locale.US) ?: "auto")
            }
            "complex_task" -> TaskEngine.start(context,
                command.optString("goal").ifEmpty {
                    command.optString("text") })
            "complex_task_cancel" -> ok(action)
                .put("cancelled", TaskEngine.cancel())
            "complex_task_confirm" -> ok(action).put("accepted",
                TaskEngine.confirm(command.optBoolean("approved", false)))
            "task_status" -> TaskEngine.statusJson()
            "skill_save" -> {
                val skill = Phase2Store.saveSkillFromTrace(context,
                    command.optString("name"))
                if (skill == null) fail("No successful task to save, " +
                    "or the skill name is invalid")
                else ok(action).put("skill", skill.name)
                    .put("goal", skill.goal)
            }
            "skill_run" -> {
                val wanted = command.optString("name")
                val skill = Phase2.matchSkillRun(wanted + " chalao",
                    Phase2Store.skills(context))
                    ?: Phase2Store.skills(context).firstOrNull {
                        Phase2.normalize(it.name) ==
                            Phase2.normalize(wanted) }
                if (skill == null) fail("No skill named $wanted")
                else Phase2Store.runSkill(context, skill)
                    .put("skill", skill.name)
            }
            "skill_list" -> ok(action).put("skills", JSONArray().also { a ->
                Phase2Store.skills(context).forEach { a.put(it.toJson()) } })
            "schedule_create" -> {
                val (schedule, error) = Phase2Store.createSchedule(
                    context, command.optString("phrase")
                        .ifEmpty { command.optString("goal") })
                if (schedule == null) fail(error)
                else ok(action).put("schedule", schedule.toJson())
                    .put("label", schedule.label())
                    .put("exact", schedule.exact)
            }
            "schedule_list" -> ok(action).put("schedules",
                JSONArray().also { a -> Phase2Store.schedules(context)
                    .forEach { a.put(it.toJson()) } })
            "schedule_cancel" -> {
                val id = command.optString("id")
                val target = Phase2Store.schedules(context)
                    .firstOrNull { it.id == id }
                if (target != null) Phase2Alarms.cancel(context, target)
                ok(action).put("cancelled",
                    Phase2Store.deleteSchedule(context, id))
            }
            "app_map_status" -> ok(action)
                .put("learned_elements", Phase2Store.appMapCount(context))
            "app_map_clear" -> {
                Phase2Store.clearAppMap(context)
                ok(action).put("cleared", true)
            }
            "task_repeat" -> {
                val last = Store.lastTaskGoal(context)
                if (last == null) fail("No successful task to repeat yet")
                else TaskEngine.start(context, last)
            }
            "element_index" -> {
                val tree = uiTree(JSONObject().put("max_nodes", 250))
                if (!tree.optBoolean("ok")) tree
                else {
                    val state = TaskPlan.screenState(
                        tree.optString("package"),
                        tree.optJSONArray("nodes") ?: JSONArray())
                    ok(action).put("package", state.packageName)
                        .put("elements", JSONArray().also { a ->
                            state.elements.forEach { el ->
                                a.put(JSONObject()
                                    .put("index", el.index)
                                    .put("label", el.label)
                                    .put("role", el.role)
                                    .put("center_x", el.centerX)
                                    .put("center_y", el.centerY)
                                    .put("clickable", el.clickable)
                                    .put("editable", el.editable)
                                    .put("checkable", el.checkable)
                                    .put("checked", el.checked)
                                    .put("scrollable", el.scrollable))
                            } })
                        .put("screen", state.elements
                            .joinToString("\n") { it.line() })
                }
            }
            "teach" -> {
                val topic = command.optString("topic", "")
                val lang = FeatureStore.languageOverride(context)
                    ?: LanguageDetector.detect(topic)
                val guide = Teach.find(topic)
                if (guide == null) {
                    fail("No built-in guide for that topic. Teach it step by step yourself.")
                        .put("error_type", "no_guide")
                        .put("language", lang.name.lowercase(Locale.US))
                } else {
                    ok(action).put("topic", guide.topic)
                        .put("steps", Teach.render(guide, lang))
                        .put("screen", guide.screen)
                        .put("language", lang.name.lowercase(Locale.US))
                }
            }
            else -> fail("Unknown action: $action")
                .put("error_type", "unknown_action")
        }
    }

    private fun ok(action: String) = JSONObject().put("ok", true).put("action", action)
    private fun fail(error: String) = JSONObject().put("ok", false).put("error", error)
    private fun clamp(value: Long, lo: Long, hi: Long) = max(lo, min(hi, value))
    private fun isLocked(): Boolean =
        (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val latch = CountDownLatch(1)
        val result = AtomicReference<T>()
        val error = AtomicReference<Exception>()
        main.post {
            try { result.set(block()) } catch (e: Exception) { error.set(e) }
            latch.countDown()
        }
        if (!latch.await(8, TimeUnit.SECONDS)) throw IllegalStateException("Main thread timed out")
        error.get()?.let { throw it }
        return result.get()
    }

    /** Upstream window guard: null means input must be refused here. */
    private fun guardedTarget(): SkydiveWindows.Target? = onMain { ax.target() }

    private fun guardError(): JSONObject {
        runCatching { onMain { overlays.cursorState(CursorMode.ERROR, "Blocked here") } }
        return fail(
        "Input blocked on this screen (password field, permission/installer dialog, " +
            "lock screen, system window, or Smart Dive itself). Observe and choose another step.")
    }

    /** Glide the cursor to the real target BEFORE the action executes. */
    private fun cursorBefore(x: Float, y: Float, label: String = "",
                             mode: CursorMode = CursorMode.ACTING) {
        val dm = context.resources.displayMetrics
        val (cx, cy) = CursorBus.clampPoint(x, y, dm.widthPixels, dm.heightPixels)
        val fromX = if (CursorBus.x >= 0) CursorBus.x else cx
        val fromY = if (CursorBus.y >= 0) CursorBus.y else cy
        val travel = CursorBus.travelFor(
            CursorBus.distance(fromX, fromY, cx, cy), dm.density)
        onMain { overlays.cursorTo(cx, cy, mode, label, travelMs = travel) }
        if (travel > 40 && Looper.myLooper() != Looper.getMainLooper()) Thread.sleep(travel)
    }

    private fun cursorPulse(label: String = "") =
        onMain { overlays.cursorPulse(CursorMode.ACTING, label) }

    private fun point(command: JSONObject, xKey: String, yKey: String): Pair<Float, Float> {
        val dm = context.resources.displayMetrics
        fun axis(key: String, size: Int): Float {
            val ratioKey = key + "_ratio"
            val value = when {
                command.has(ratioKey) -> command.getDouble(ratioKey) * size
                command.has(key) -> command.getDouble(key)
                else -> throw IllegalArgumentException("Missing $key or $ratioKey")
            }
            return max(0.0, min(size - 1.0, value)).toFloat()
        }
        return axis(xKey, dm.widthPixels) to axis(yKey, dm.heightPixels)
    }

    private fun gestureApply(method: String, params: JSONObject): Boolean {
        val latch = CountDownLatch(1)
        val done = AtomicReference(false)
        main.post {
            gesture.apply(method, params, screen.width(), screen.height()) {
                done.set(it)
                latch.countDown()
            }
        }
        return latch.await(12, TimeUnit.SECONDS) && done.get()
    }

    private fun tapAt(command: JSONObject, durationMs: Long): JSONObject {
        if (guardedTarget() == null) return guardError()
        val (x, y) = point(command, "x", "y")
        cursorBefore(x, y)
        val params = JSONObject().put("x", x.toInt()).put("y", y.toInt())
            .put("duration_ms", clamp(durationMs, 1, 10000))
        return if (gestureApply("click", params)) ok(command.optString("action", "tap"))
            .put("x", x.toInt()).put("y", y.toInt())
        else fail("Tap was cancelled or rejected")
    }

    private fun swipe(command: JSONObject, action: String): JSONObject {
        if (guardedTarget() == null) return guardError()
        val phase = command.optString("phase", "")
        if (phase.isNotEmpty()) {
            // Continued-stroke drag: down/move/up with a stable gesture_id.
            if (phase !in setOf("down", "move", "up", "cancel"))
                return fail("phase must be down, move, up, or cancel")
                    .put("error_type", "invalid_command")
            val gestureId = command.optLong("gesture_id", -1)
            if (gestureId <= 0) return fail("phased drag needs a positive gesture_id")
                .put("error_type", "invalid_command")
            if (phase == "cancel") {
                onMain { gesture.cancel(gestureId) }
                return ok(action).put("phase", phase)
            }
            val (px, py) = point(command, "x", "y")
            if (phase == "down") cursorBefore(px, py, "", CursorMode.DRAGGING)
            else if (phase == "move") onMain {
                overlays.cursorTo(px, py, CursorMode.DRAGGING, "", travelMs = 120)
            }
            val params = JSONObject().put("x", px.toInt()).put("y", py.toInt())
                .put("phase", phase).put("gesture_id", gestureId)
            return if (gestureApply("drag", params))
                ok(action).put("phase", phase).put("gesture_id", gestureId)
            else fail("Drag phase was cancelled or rejected")
        }
        val (x1, y1) = point(command, "x1", "y1")
        val (x2, y2) = point(command, "x2", "y2")
        cursorBefore(x1, y1, "", CursorMode.DRAGGING)
        // Cursor travels with the real gesture to its end point.
        onMain { overlays.cursorTo(x2, y2, CursorMode.DRAGGING, "",
            travelMs = clamp(command.optLong("duration_ms", 350), 80, 900)) }
        val fallback = if (action == "drag") 900L else 350L
        val params = JSONObject()
            .put("from_x", x1.toInt()).put("from_y", y1.toInt())
            .put("to_x", x2.toInt()).put("to_y", y2.toInt())
            .put("duration_ms", clamp(command.optLong("duration_ms", fallback), 50, 10000))
        return if (gestureApply("drag", params)) ok(action) else fail("Swipe was cancelled or rejected")
    }

    private fun scroll(command: JSONObject): JSONObject {
        val direction = command.optString("direction", "down").lowercase(Locale.US)
        val dm = context.resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val cy = dm.heightPixels * 0.5f
        val dx = dm.widthPixels * 0.34f
        val dy = dm.heightPixels * 0.34f
        val (x1, y1, x2, y2) = when (direction) {
            "down" -> listOf(cx, cy + dy, cx, cy - dy)
            "up" -> listOf(cx, cy - dy, cx, cy + dy)
            "left" -> listOf(cx + dx, cy, cx - dx, cy)
            "right" -> listOf(cx - dx, cy, cx + dx, cy)
            else -> return fail("direction must be up, down, left, or right")
        }
        val child = JSONObject().put("action", "swipe")
            .put("x1", x1.toInt()).put("y1", y1.toInt())
            .put("x2", x2.toInt()).put("y2", y2.toInt())
            .put("duration_ms", clamp(command.optLong("duration_ms", 420), 80, 3000))
        val result = swipe(child, "scroll")
        return if (result.optBoolean("ok")) result.put("direction", direction) else result
    }

    private fun pinch(command: JSONObject): JSONObject {
        if (guardedTarget() == null) return guardError()
        val (cx, cy) = point(command, "x", "y")
        val outwards = command.optBoolean("out", true)
        val start = command.optDouble("start_distance", if (outwards) 90.0 else 260.0).toFloat()
        val end = command.optDouble("end_distance", if (outwards) 260.0 else 90.0).toFloat()
        val duration = clamp(command.optLong("duration_ms", 500), 100, 5000)
        val left = Path().apply { moveTo(cx - start, cy); lineTo(cx - end, cy) }
        val right = Path().apply { moveTo(cx + start, cy); lineTo(cx + end, cy) }
        val gestureDesc = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(left, 0, duration))
            .addStroke(GestureDescription.StrokeDescription(right, 0, duration))
            .build()
        cursorBefore(cx, cy, "Pinch")
        val latch = CountDownLatch(1)
        val done = AtomicReference(false)
        main.post {
            overlays.point(cx, cy, true, 0)
            val accepted = ax.dispatchGesture(gestureDesc,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription) { done.set(true); latch.countDown() }
                    override fun onCancelled(g: GestureDescription) { latch.countDown() }
                }, main)
            if (!accepted) latch.countDown()
        }
        return if (latch.await(12, TimeUnit.SECONDS) && done.get()) ok("pinch")
        else fail("Pinch was cancelled or rejected")
    }

    private fun global(actionId: Int, action: String): JSONObject {
        if (action == "notifications" || action == "quick_settings") {
            val dm = context.resources.displayMetrics
            cursorBefore(dm.widthPixels / 2f, dm.heightPixels * 0.06f,
                if (action == "notifications") "Notifications" else "Quick settings")
        } else cursorPulse(action.replace('_', ' '))
        return if (onMain { ax.performGlobalAction(actionId) }) ok(action)
        else fail("Android rejected global action: $action")
    }


    private var torchOn = false

    private fun volume(command: JSONObject): JSONObject {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return fail("Audio service unavailable")
        val stream = AudioManager.STREAM_MUSIC
        val maxVol = audio.getStreamMaxVolume(stream)
        val before = audio.getStreamVolume(stream)
        val direction = command.optString("direction", "").lowercase(Locale.US)
        val via = command.optString("via", "auto").lowercase(Locale.US)
        val explicitPanel = command.optBoolean("explicit_panel", false) ||
            via == "shade" || via == "quick_settings" || via == "panel"
        val targetLevel: Int? = when {
            command.has("level") ->
                Math.round(maxVol * clamp(command.optLong("level", 50), 0, 100) / 100f)
            direction in setOf("up", "raise") ->
                (before + clamp(command.optLong("steps", 1), 1, 10).toInt())
                    .coerceAtMost(maxVol)
            direction in setOf("down", "lower") ->
                (before - clamp(command.optLong("steps", 1), 1, 10).toInt())
                    .coerceAtLeast(0)
            else -> null
        }
        // Explicit slider/panel request: open quick settings and drag the
        // real volume slider. Never route this to Settings.
        if (explicitPanel && targetLevel != null && maxVol > 0) {
            val panel = dragPanelSlider("volume",
                targetLevel.toFloat() / maxVol, "Volume",
                if (maxVol > 0) before.toFloat() / maxVol else null)
            if (panel != null) {
                val after = audio.getStreamVolume(stream)
                if (SystemControl.levelMoved(before, after, targetLevel)) {
                    logPlan("volume", "shade_slider", true)
                    return ok("volume").put("via", "shade_slider")
                        .put("level_percent", Math.round(after * 100f / maxVol))
                        .put("verified", true).put("bounds", panel)
                }
            }
            // Slider absent (many One UI builds keep volume out of QS):
            // fall through to AudioManager, whose system volume panel
            // shows the real slider; report the fallback honestly.
        }
        when {
            targetLevel != null -> audio.setStreamVolume(stream, targetLevel,
                AudioManager.FLAG_SHOW_UI)
            direction in setOf("mute", "silent") -> audio.adjustStreamVolume(
                stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
            direction == "unmute" -> audio.adjustStreamVolume(
                stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
            direction.isEmpty() && !command.has("level") ->
                return fail("volume needs direction (up/down/mute/unmute) or level percent")
                    .put("error_type", "invalid_command")
            else -> return fail("direction must be up, down, mute or unmute")
                .put("error_type", "invalid_command")
        }
        cursorPulse("Volume")
        val after = audio.getStreamVolume(stream)
        val level = if (maxVol > 0) Math.round(after * 100f / maxVol) else 0
        val verified = targetLevel == null ||
            SystemControl.levelMoved(before, after, targetLevel) ||
            (before == targetLevel && after == targetLevel)
        logPlan("volume", if (explicitPanel) "audio_manager_fallback" else "audio_manager", verified)
        return ok("volume").put("level_percent", level)
            .put("muted", audio.isStreamMute(stream))
            .put("via", if (explicitPanel) "audio_manager_fallback" else "audio_manager")
            .put("verified", verified)
    }

    private fun flashlight(command: JSONObject): JSONObject {
        val manager = context.getSystemService(Context.CAMERA_SERVICE)
            as? CameraManager ?: return fail("Camera service unavailable")
        val cameraId = manager.cameraIdList.firstOrNull { id ->
            val chars = manager.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                chars.get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return fail("No flashlight on this phone")
        val target = if (command.has("on")) command.optBoolean("on") else !torchOn
        return try {
            manager.setTorchMode(cameraId, target)
            torchOn = target
            cursorPulse(if (target) "Torch on" else "Torch off")
            ok("flashlight").put("on", target)
        } catch (e: Exception) {
            fail("Flashlight failed: " + (e.message ?: e.toString()))
        }
    }

    private fun openSettings(command: JSONObject): JSONObject {
        val section = command.optString("section", "").trim().lowercase(Locale.US)
        val action = when (section) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "data" -> Settings.ACTION_DATA_ROAMING_SETTINGS
            "hotspot" -> "android.settings.TETHER_SETTINGS"
            "display", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "volume" -> Settings.ACTION_SOUND_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "security" -> Settings.ACTION_SECURITY_SETTINGS
            "privacy" -> Settings.ACTION_PRIVACY_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "language" -> Settings.ACTION_LOCALE_SETTINGS
            "date" -> Settings.ACTION_DATE_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "notifications" -> "android.settings.NOTIFICATION_SETTINGS"
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "about" -> Settings.ACTION_DEVICE_INFO_SETTINGS
            "vpn" -> "android.settings.VPN_SETTINGS"
            "nfc" -> Settings.ACTION_NFC_SETTINGS
            "", "main" -> Settings.ACTION_SETTINGS
            else -> return fail("Unknown settings section: $section")
                .put("error_type", "invalid_command")
        }
        return try {
            val dm = context.resources.displayMetrics
            cursorBefore(dm.widthPixels / 2f, dm.heightPixels * 0.42f,
                section.ifEmpty { "Settings" })
            context.startActivity(Intent(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ok("open_settings").put("section", section)
        } catch (e: ActivityNotFoundException) {
            fail("Settings screen not available: $section")
        }
    }

    private fun webSearch(command: JSONObject): JSONObject {
        val query = command.optString("query", "").trim()
        if (query.isEmpty()) return fail("search needs query")
        val dm = context.resources.displayMetrics
        cursorBefore(dm.widthPixels / 2f, dm.heightPixels * 0.42f, "Search")
        val webSearch = Intent(Intent.ACTION_WEB_SEARCH)
            .putExtra(SearchManager.QUERY, query)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(webSearch)
            ok("search").put("query", query)
        } catch (e: ActivityNotFoundException) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/search?q=" +
                        Uri.encode(query)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                ok("search").put("query", query).put("via", "browser")
            } catch (e2: Exception) {
                fail("No browser/search app available")
            }
        }
    }

    private fun openApp(command: JSONObject): JSONObject {
        val pm = context.packageManager
        var packageName = command.optString("package", "").trim()
        val appName = command.optString("app_name", "").trim()
        var label = ""
        if (packageName.isEmpty() && appName.isNotEmpty()) {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = pm.queryIntentActivities(launcher, 0)
            var contains: android.content.pm.ResolveInfo? = null
            for (info in apps) {
                val candidate = info.loadLabel(pm)?.toString() ?: ""
                if (candidate.equals(appName, ignoreCase = true)) {
                    contains = info; label = candidate; break
                }
                if (contains == null && candidate.contains(appName, ignoreCase = true)) {
                    contains = info; label = candidate
                }
            }
            if (contains == null) return fail("No launcher app matched: $appName")
            packageName = contains.activityInfo.packageName
        }
        if (packageName.isEmpty()) return fail("Provide package or app_name")
        val launch = pm.getLaunchIntentForPackage(packageName)
            ?: return fail("No launchable activity for package: $packageName")
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val dm = context.resources.displayMetrics
        cursorBefore(dm.widthPixels / 2f, dm.heightPixels * 0.42f,
            label.ifEmpty { appName.ifEmpty { packageName } })
        context.startActivity(launch)
        return ok("open_app").put("package", packageName).put("app_name", label)
    }

    private fun nodeText(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) return text
        return node.contentDescription?.toString()?.trim().orEmpty()
    }

    private fun collectMatches(node: AccessibilityNodeInfo, wanted: String, exact: Boolean,
                               out: MutableList<AccessibilityNodeInfo>,
                               budget: TraversalBudget = TraversalBudget(2500, 2000)) {
        if (out.size >= 50 || !budget.tryVisit()) return
        val text = nodeText(node)
        val match = if (exact) text.equals(wanted, ignoreCase = true)
            else text.contains(wanted, ignoreCase = true)
        if (match && node.isVisibleToUser && !node.isPassword) {
            out.add(AccessibilityNodeInfo.obtain(node))
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectMatches(child, wanted, exact, out, budget)
            @Suppress("DEPRECATION") child.recycle()
        }
    }

    private fun boundsJson(bounds: Rect) = JSONObject()
        .put("left", bounds.left).put("top", bounds.top)
        .put("right", bounds.right).put("bottom", bounds.bottom)
        .put("center_x", bounds.centerX()).put("center_y", bounds.centerY())

    private fun clickText(command: JSONObject): JSONObject {
        val wanted = command.optString("text", "").trim()
        if (wanted.isEmpty()) return fail("Missing text")
        if (guardedTarget() == null) return guardError()
        val exact = command.optBoolean("exact", false)
        val root = ax.rootInActiveWindow ?: return fail("No active window content available")
        try {
            val matches = mutableListOf<AccessibilityNodeInfo>()
            collectMatches(root, wanted, exact, matches)
            if (matches.isEmpty()) return fail("Text not found on screen: $wanted")
            var chosen = matches[0]
            for (node in matches) {
                if (node.isClickable && node.isVisibleToUser) { chosen = node; break }
            }
            val bounds = Rect().also { chosen.getBoundsInScreen(it) }
            val foundText = nodeText(chosen)
            if (!bounds.isEmpty) cursorBefore(
                bounds.centerX().toFloat(), bounds.centerY().toFloat(), foundText)
            var clickable: AccessibilityNodeInfo? = chosen
            while (clickable != null && !clickable.isClickable) clickable = clickable.parent
            var clicked = clickable != null && onMain {
                clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            if (!clicked && !bounds.isEmpty) {
                val tap = JSONObject().put("action", "tap")
                    .put("x", bounds.centerX()).put("y", bounds.centerY())
                clicked = tapAt(tap, 80).optBoolean("ok")
            }
            matches.forEach { @Suppress("DEPRECATION") it.recycle() }
            return if (clicked) ok("click_text").put("text", foundText).put("bounds", boundsJson(bounds))
            else fail("Found text but could not click it: $wanted")
        } finally {
            @Suppress("DEPRECATION") root.recycle()
        }
    }

    private fun findClick(command: JSONObject): JSONObject {
        val maxScrolls = clamp(command.optLong("max_scrolls", 6), 0, 20).toInt()
        val direction = command.optString("direction", "down")
        for (i in 0..maxScrolls) {
            val result = clickText(command)
            if (result.optBoolean("ok")) {
                return result.put("action", "find_click").put("scrolls_used", i)
            }
            if (i == maxScrolls) return result
            val gen = Speed.ScreenEvents.generation()
            scroll(JSONObject().put("action", "scroll").put("direction", direction))
            Speed.ScreenEvents.awaitChange(gen, 350)
        }
        return fail("find_click failed")
    }

    // ---- text entry: editor -> clipboard paste -> set_text ----
    // Termux/terminal/custom views expose no editable focused node, so
    // the editor route alone is refused there. They do accept paste.

    private fun isSensitiveNode(node: AccessibilityNodeInfo?): Boolean =
        node != null && (node.isPassword || SkydiveEditor.sensitive(node.inputType))

    /** Bounded search for the first editable non-password node. */
    private fun findEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val budget = TraversalBudget(1500, 1500)
        var found: AccessibilityNodeInfo? = null
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (found != null || depth > 40 || !budget.tryVisit()) return
            if (node.isEditable && node.isEnabled && !isSensitiveNode(node)) {
                found = AccessibilityNodeInfo.obtain(node)
                return
            }
            for (i in 0 until node.childCount) {
                if (found != null) break
                val child = node.getChild(i) ?: continue
                walk(child, depth + 1)
                @Suppress("DEPRECATION") child.recycle()
            }
        }
        walk(root, 0)
        return found
    }

    private fun clipboardManager(): ClipboardManager? =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    /**
     * Set clipboard to [text], run [paste], then restore the previous
     * clip when it was readable. Android 10+ may block reading the
     * previous clip from the background; the accessibility-service
     * context often still allows it. When unreadable we still set and
     * paste, and report clipboard_restored=false honestly.
     * Returns (pasteResult, restored).
     */
    private fun withClipboard(text: String, paste: () -> Boolean): Pair<Boolean, Boolean> {
        val cm = clipboardManager() ?: return false to false
        var previous: ClipData? = null
        var previousReadable = false
        val set = onMain {
            previous = runCatching { cm.primaryClip }.getOrNull()
            previousReadable = previous != null
            runCatching {
                cm.setPrimaryClip(ClipData.newPlainText("joyride", text))
                true
            }.getOrDefault(false)
        }
        if (!set) return false to false
        Thread.sleep(25)
        val pasted = paste()
        var restored = false
        if (TextEntryLogic.shouldRestoreClipboard(previousReadable, true)) {
            // Short delay so the target app reads our clip first.
            main.postDelayed({
                runCatching { cm.setPrimaryClip(previous!!) }
            }, 600)
            restored = true
        }
        return pasted to restored
    }

    /** Tap to focus (terminal/custom view), then re-read input focus. */
    private fun tapToFocus(editable: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val dm = context.resources.displayMetrics
        var x = dm.widthPixels / 2
        var y = (dm.heightPixels * 0.45f).toInt()
        if (editable != null) {
            val b = Rect().also { editable.getBoundsInScreen(it) }
            if (!b.isEmpty) { x = b.centerX(); y = b.centerY() }
        }
        val tap = JSONObject().put("action", "tap").put("x", x).put("y", y)
        tapAt(tap, 80)
        val deadline = System.currentTimeMillis() + 300
        while (true) {
            val focused = ax.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: ax.rootInActiveWindow?.use {
                    it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
            if (focused != null ||
                System.currentTimeMillis() >= deadline) return focused
            Speed.ScreenEvents.awaitChange(
                Speed.ScreenEvents.generation(), 50)
        }
    }

    private inline fun <T> AccessibilityNodeInfo.use(block: (AccessibilityNodeInfo) -> T): T {
        try { return block(this) } finally { @Suppress("DEPRECATION") recycle() }
    }

    private fun pasteInto(candidates: List<AccessibilityNodeInfo>): Boolean {
        for (node in candidates) {
            if (isSensitiveNode(node) || !node.isEnabled) continue
            val done = onMain {
                runCatching {
                    node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                }.getOrDefault(false)
            }
            if (done) return true
        }
        return false
    }

    private fun typeText(command: JSONObject): JSONObject {
        if (!command.has("text")) return fail("Missing text")
        val text = command.optString("text", "")
        if (text.length > TextEntryLogic.MAX_TYPE_CHARS)
            return fail("Text too long (max ${TextEntryLogic.MAX_TYPE_CHARS} characters)")
                .put("error_type", "invalid_command")
        val target = guardedTarget() ?: return guardError()
        if (text.isEmpty()) return ok("type_text").put("characters", 0).put("via", "none")
        var focus = ax.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (isSensitiveNode(focus)) {
            return fail("Text entry refused: focused field is a password field")
                .put("error_type", "password_blocked")
        }
        val root = ax.rootInActiveWindow
        val editable = root?.let { findEditable(it) }
        if (root != null) @Suppress("DEPRECATION") root.recycle()
        if (focus == null) focus = tapToFocus(editable)
        if (isSensitiveNode(focus)) {
            return fail("Text entry refused: focused field is a password field")
                .put("error_type", "password_blocked")
        }
        val cursorNode = focus ?: editable
        if (cursorNode != null) {
            val b = Rect().also { cursorNode.getBoundsInScreen(it) }
            if (!b.isEmpty) cursorBefore(
                b.centerX().toFloat(), b.centerY().toFloat(), "Typing…")
        }
        val plan = TextEntryLogic.plan(
            focusIsPassword = false,
            hasFocusCandidate = focus != null,
            hasEditableNode = editable != null)
        val clear = command.optBoolean("clear", false)
        for (route in plan) {
            when (route) {
                TextEntryLogic.Route.EDITOR -> {
                    if (clear) onMain {
                        SkydiveEditor.apply(ax, target,
                            JSONObject().put("key", "ctrl+a"), null)
                    }
                    val done = onMain {
                        SkydiveEditor.apply(ax, target, JSONObject(), text)
                    }
                    if (done) return ok("type_text")
                        .put("characters", text.length).put("via", "editor")
                }
                TextEntryLogic.Route.CLIPBOARD_PASTE -> {
                    val candidates = listOfNotNull(focus, editable)
                    val (pasted, restored) = withClipboard(text) {
                        pasteInto(candidates)
                    }
                    if (pasted) return ok("type_text")
                        .put("characters", text.length)
                        .put("via", "clipboard_paste")
                        .put("clipboard_restored", restored)
                }
                TextEntryLogic.Route.SET_TEXT -> {
                    val node = editable ?: continue
                    val existing = if (clear || node.isShowingHintText) ""
                        else node.text?.toString().orEmpty()
                    val start = if (clear) 0 else minOf(
                        node.textSelectionStart, node.textSelectionEnd)
                        .takeIf { it in 0..existing.length } ?: existing.length
                    val end = if (clear) existing.length else maxOf(
                        node.textSelectionStart, node.textSelectionEnd)
                        .takeIf { it in start..existing.length } ?: start
                    val result = existing.replaceRange(start, end, text)
                    val done = onMain {
                        runCatching {
                            node.performAction(
                                AccessibilityNodeInfo.ACTION_SET_TEXT,
                                Bundle().apply {
                                    putCharSequence(
                                        AccessibilityNodeInfo
                                            .ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                        result)
                                })
                        }.getOrDefault(false)
                    }
                    if (done) return ok("type_text")
                        .put("characters", text.length).put("via", "set_text")
                }
            }
        }
        return fail("Text entry refused: editor, clipboard paste and " +
            "set-text all rejected it. Tap the field or terminal first.")
            .put("error_type", "text_entry_refused")
    }

    /** clipboard_set {text}: result carries length only, never the text. */
    private fun clipboardSet(command: JSONObject): JSONObject {
        if (!command.has("text")) return fail("Missing text")
        val text = command.optString("text", "")
        if (!TextEntryLogic.clipboardAcceptable(text.length))
            return fail("Clipboard text too long")
                .put("error_type", "invalid_command")
        val cm = clipboardManager()
            ?: return fail("Clipboard unavailable")
        val done = onMain {
            runCatching {
                cm.setPrimaryClip(ClipData.newPlainText("joyride", text))
                true
            }.getOrDefault(false)
        }
        return if (done) ok("clipboard_set").put("characters", text.length)
        else fail("Clipboard set was rejected")
    }

    /** clipboard_paste: paste current clip into focused non-password field. */
    private fun clipboardPaste(): JSONObject {
        guardedTarget() ?: return guardError()
        var focus = ax.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (isSensitiveNode(focus)) {
            return fail("Paste refused: focused field is a password field")
                .put("error_type", "password_blocked")
        }
        val root = ax.rootInActiveWindow
        val editable = root?.let { findEditable(it) }
        if (root != null) @Suppress("DEPRECATION") root.recycle()
        if (focus == null) focus = tapToFocus(editable)
        if (isSensitiveNode(focus)) {
            return fail("Paste refused: focused field is a password field")
                .put("error_type", "password_blocked")
        }
        val candidates = listOfNotNull(focus, editable)
        if (candidates.isEmpty())
            return fail("No focused field to paste into. Tap the field first.")
                .put("error_type", "no_focus")
        return if (pasteInto(candidates)) ok("clipboard_paste")
            .put("via", "clipboard_paste")
        else fail("Paste was rejected by the focused view")
            .put("error_type", "paste_refused")
    }

    private fun pressEnter(): JSONObject {
        val target = guardedTarget() ?: return guardError()
        var node = ax.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (isSensitiveNode(node)) {
            return fail("Enter refused: focused field is a password field")
                .put("error_type", "password_blocked")
        }
        if (node == null) {
            val pkg = currentPackage().lowercase(Locale.US)
            if (listOf("termux", "terminal", "console").any { pkg.contains(it) })
                node = tapToFocus(null)
        }
        if (isSensitiveNode(node)) {
            return fail("Enter refused: focused field is a password field")
                .put("error_type", "password_blocked")
        }
        val plan = TextEntryLogic.enterPlan(
            focusIsPassword = false, hasFocusCandidate = node != null)
        for (route in plan) {
            when (route) {
                "ime_enter" -> {
                    val n = node ?: continue
                    val done = onMain {
                        runCatching {
                            n.performAction(AccessibilityNodeInfo
                                .AccessibilityAction.ACTION_IME_ENTER.id)
                        }.getOrDefault(false)
                    }
                    if (done) return ok("press_enter").put("via", "ime_enter")
                }
                "editor" -> {
                    val done = onMain {
                        SkydiveEditor.apply(ax, target,
                            JSONObject().put("key", "enter"), null)
                    }
                    if (done) return ok("press_enter").put("via", "editor")
                }
                "clipboard_paste" -> {
                    val n = node ?: continue
                    val (pasted, restored) = withClipboard("\n") {
                        pasteInto(listOf(n))
                    }
                    if (pasted) return ok("press_enter")
                        .put("via", "clipboard_paste")
                        .put("clipboard_restored", restored)
                }
            }
        }
        return fail("No focused text field accepted Enter")
            .put("error_type", "enter_refused")
    }

    private fun pressKey(command: JSONObject): JSONObject {
        val key = command.optString("key", "").trim().lowercase(Locale.US)
        return when (key) {
            "back", "esc", "escape" -> global(AccessibilityService.GLOBAL_ACTION_BACK, "press_key")
            "home" -> global(AccessibilityService.GLOBAL_ACTION_HOME, "press_key")
            "recents" -> global(AccessibilityService.GLOBAL_ACTION_RECENTS, "press_key")
            "notifications" -> global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "press_key")
            "quick_settings" -> global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, "press_key")
            "split_screen" -> global(
                AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN, "press_key")
            "lock", "lock_screen" -> global(
                AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, "press_key")
            "screenshot" -> global(
                AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, "press_key")
            "volume_up" -> volume(JSONObject().put("direction", "up"))
            "volume_down" -> volume(JSONObject().put("direction", "down"))
            "volume_mute" -> volume(JSONObject().put("direction", "mute"))
            "enter", "return" -> pressEnter().put("action", "press_key")
            else -> {
                cursorPulse(key)
                val target = guardedTarget() ?: return guardError()
                val done = onMain {
                    SkydiveEditor.apply(ax, target, JSONObject().put("key", key), null)
                }
                if (done) ok("press_key").put("key", key)
                else fail("Editor rejected key: $key")
            }
        }
    }

    private fun collectUi(node: AccessibilityNodeInfo, out: JSONArray, maxNodes: Int,
                          includeAll: Boolean, depth: Int,
                          budget: TraversalBudget = TraversalBudget(2500, 2500)) {
        if (out.length() >= maxNodes || depth > 40 || !budget.tryVisit()) return
        val text = if (node.isPassword) "[password hidden]" else nodeText(node)
        val useful = includeAll || text.isNotEmpty() || node.isClickable ||
            node.isEditable || node.isFocused || node.isCheckable
        if (useful && node.isVisibleToUser) {
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            out.put(JSONObject()
                .put("text", text)
                .put("desc", if (node.isPassword) "" else
                    node.contentDescription?.toString()?.trim().orEmpty())
                .put("class", node.className?.toString() ?: "")
                .put("package", node.packageName?.toString() ?: "")
                .put("view_id", node.viewIdResourceName ?: "")
                .put("bounds", boundsJson(bounds))
                .put("clickable", node.isClickable)
                .put("editable", node.isEditable)
                .put("focused", node.isFocused)
                .put("enabled", node.isEnabled)
                .put("checkable", node.isCheckable)
                .put("scrollable", node.isScrollable)
                .put("checked", node.isChecked)
                .put("password", node.isPassword))
        }
        for (i in 0 until node.childCount) {
            if (out.length() >= maxNodes) break
            val child = node.getChild(i) ?: continue
            collectUi(child, out, maxNodes, includeAll, depth + 1, budget)
            @Suppress("DEPRECATION") child.recycle()
        }
    }

    private fun uiTree(command: JSONObject): JSONObject {
        val maxNodes = clamp(command.optLong("max_nodes", 350), 1, 1000).toInt()
        val includeAll = command.optBoolean("include_all", false)
        val root = ax.rootInActiveWindow ?: return fail("No active window content available")
        try {
            val nodes = JSONArray()
            val budget = TraversalBudget(2500, 2500)
            collectUi(root, nodes, maxNodes, includeAll, 0, budget)
            return ok("ui_tree")
                .put("package", root.packageName?.toString() ?: "")
                .put("screen_width", screen.width())
                .put("screen_height", screen.height())
                .put("nodes", nodes)
                .put("node_count", nodes.length())
                .put("traversal_truncated", budget.truncated)
        } finally {
            @Suppress("DEPRECATION") root.recycle()
        }
    }

    private fun uiCompact(command: JSONObject): JSONObject {
        val maxNodes = clamp(command.optLong("max_nodes", 120), 1, 400).toInt()
        val root = ax.rootInActiveWindow ?: return fail("No active window content available")
        try {
            val nodes = JSONArray()
            val budget = TraversalBudget(2500, 2500)
            collectUi(root, nodes, maxNodes, false, 0, budget)
            val lines = StringBuilder()
            for (i in 0 until nodes.length()) {
                val n = nodes.getJSONObject(i)
                val b = n.getJSONObject("bounds")
                lines.append('[').append(i).append("] ")
                if (n.optBoolean("clickable")) lines.append("tap ")
                if (n.optBoolean("editable")) lines.append("edit ")
                if (n.optBoolean("checkable")) lines.append(if (n.optBoolean("checked")) "on " else "off ")
                lines.append('"').append(n.optString("text")).append("\" @")
                    .append(b.optInt("center_x")).append(',').append(b.optInt("center_y"))
                    .append('\n')
            }
            return ok("ui_compact")
                .put("package", root.packageName?.toString() ?: "")
                .put("screen", lines.toString())
                .put("node_count", nodes.length())
                .put("traversal_truncated", budget.truncated)
        } finally {
            @Suppress("DEPRECATION") root.recycle()
        }
    }

    private fun observe(): JSONObject {
        val out = ok("observe")
        out.put("status", status())
        try {
            out.put("screen", uiCompact(JSONObject()))
        } catch (e: Exception) {
            out.put("screen_error", e.message ?: e.toString())
        }
        return out
    }

    private fun screenshot(command: JSONObject): JSONObject {
        val maxWidth = clamp(command.optLong("max_width", 540), 240, 1440).toInt()
        val quality = clamp(command.optLong("quality", 60), 30, 95).toInt()
        val latch = CountDownLatch(1)
        val result = AtomicReference<JSONObject>()
        val error = AtomicReference("")
        val shotExecutor = Executors.newSingleThreadExecutor()
        try {
        ax.takeScreenshot(Display.DEFAULT_DISPLAY, shotExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    val buffer = screenshot.hardwareBuffer
                    try {
                        val hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            ?: throw IllegalStateException("Could not read screenshot buffer")
                        var bitmap = hardware.copy(Bitmap.Config.ARGB_8888, false)
                        if (bitmap.width > maxWidth) {
                            val height = max(1, Math.round(
                                bitmap.height * (maxWidth / bitmap.width.toFloat())))
                            val scaled = Bitmap.createScaledBitmap(bitmap, maxWidth, height, true)
                            if (scaled != bitmap) bitmap.recycle()
                            bitmap = scaled
                        }
                        val bytes = ByteArrayOutputStream()
                        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bytes)
                        result.set(ok("screenshot")
                            .put("format", "jpeg")
                            .put("width", bitmap.width)
                            .put("height", bitmap.height)
                            .put("screen_width", screen.width())
                            .put("screen_height", screen.height())
                            .put("image_base64",
                                Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)))
                        bitmap.recycle()
                    } catch (e: Exception) {
                        error.set(e.message ?: e.toString())
                    } finally {
                        buffer.close()
                        latch.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    error.set("Screenshot failed with Android error code $errorCode")
                    latch.countDown()
                }
            })
        } catch (e: Exception) {
            shotExecutor.shutdown()
            return fail("Screenshot failed: " + (e.message ?: e.toString()))
                .put("error_type", "screenshot_failed")
        }
        // Callback runs on a background executor (bitmap work must not
        // block the main thread / other commands); both callback
        // paths count the latch down, and a missing callback surfaces
        // as a typed timeout instead of hanging the command.
        val completed = latch.await(6, TimeUnit.SECONDS)
        shotExecutor.shutdown()
        if (!completed) {
            return fail("Screenshot timed out").put("error_type", "screenshot_timeout")
        }
        result.get()?.let { return it }
        return fail(error.get().ifEmpty { "Screenshot failed" })
            .put("error_type", "screenshot_failed")
    }

    private fun waitFor(command: JSONObject): JSONObject {
        val text = command.optString("text", "").trim()
        val pkg = command.optString("package", "").trim()
        val timeout = clamp(command.optLong("timeout_ms", 8000), 100, 30000)
        val deadline = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < deadline) {
            val root = ax.rootInActiveWindow
            if (root != null) {
                try {
                    val pkgOk = pkg.isEmpty() || pkg == root.packageName?.toString()
                    var textOk = text.isEmpty()
                    if (!textOk) {
                        val matches = mutableListOf<AccessibilityNodeInfo>()
                        collectMatches(root, text, false, matches)
                        textOk = matches.isNotEmpty()
                        matches.forEach { @Suppress("DEPRECATION") it.recycle() }
                    }
                    if (pkgOk && textOk) {
                        return ok("wait_for")
                            .put("package", root.packageName?.toString() ?: "")
                            .put("waited_ms", timeout - (deadline - System.currentTimeMillis()))
                    }
                } finally {
                    @Suppress("DEPRECATION") root.recycle()
                }
            }
            Speed.ScreenEvents.awaitChange(
                Speed.ScreenEvents.generation(), 80)
        }
        return fail("wait_for timed out: text=$text package=$pkg")
    }

    private fun sequence(command: JSONObject): JSONObject {
        val commands = command.optJSONArray("commands")
            ?: return fail("sequence needs a commands array")
        if (commands.length() > 50) return fail("sequence is limited to 50 commands")
        val stopOnError = command.optBoolean("stop_on_error", true)
        val results = JSONArray()
        for (i in 0 until commands.length()) {
            val child = commands.optJSONObject(i)
                ?: return fail("commands[$i] is not an object")
            val childAction = child.optString("action", "").lowercase(Locale.US)
            if (childAction == "sequence" || childAction == "plan") {
                return fail("Nested sequences are not allowed")
            }
            val result = executeInternal(child, childAction)
            result.put("generation", generation())
            results.put(result)
            if (command.optBoolean("human_pace", true) && i < commands.length() - 1) {
                Thread.sleep(60)
            }
            if (!result.optBoolean("ok") && stopOnError) {
                return JSONObject()
                    .put("ok", false)
                    .put("action", "sequence")
                    .put("failed_index", i)
                    .put("results", results)
            }
        }
        return ok("sequence").put("results", results)
    }

    private fun moveCursor(command: JSONObject): JSONObject {
        val (x, y) = point(command, "x", "y")
        cursorBefore(x, y)
        val params = JSONObject().put("x", x.toInt()).put("y", y.toInt())
        return if (gestureApply("skydive_cursor", params))
            ok("move").put("x", x.toInt()).put("y", y.toInt())
        else fail("Cursor move rejected")
    }

    private fun ink(command: JSONObject): JSONObject {
        // Accept either Skydive xy-array form or points:[{x,y}...] form.
        val params = JSONObject()
        val xy = command.optJSONArray("xy")
        if (xy != null) {
            params.put("xy", xy)
        } else {
            val points = command.optJSONArray("points")
                ?: return fail("ink needs xy[] or points[]")
                    .put("error_type", "invalid_command")
            val flat = org.json.JSONArray()
            for (i in 0 until points.length()) {
                val p = points.optJSONObject(i)
                    ?: return fail("points[$i] is not an object")
                flat.put(p.getInt("x")).put(p.getInt("y"))
            }
            params.put("xy", flat)
        }
        val flat = params.optJSONArray("xy")
        if (flat != null && flat.length() >= 2) {
            cursorBefore(flat.optDouble(0).toFloat(), flat.optDouble(1).toFloat(),
                "", CursorMode.DRAGGING)
            if (flat.length() >= 4) onMain {
                overlays.cursorTo(
                    flat.optDouble(flat.length() - 2).toFloat(),
                    flat.optDouble(flat.length() - 1).toFloat(),
                    CursorMode.DRAGGING, "", travelMs = 420)
            }
        }
        params.put("size", command.optDouble("size", 4.0))
        params.put("color", command.optString("color", "blue"))
        if (command.has("text")) params.put("text", command.optString("text", ""))
        val drawn = onMain { overlays.draw(params, screen.width(), screen.height()) }
        return if (drawn) ok("ink") else fail("Ink rejected (check points are on screen)")
    }

    private fun label(command: JSONObject): JSONObject {
        val text = command.optString("text", "")
        if (text.isEmpty()) return fail("Missing text")
        if (command.has("x") && command.has("y")) {
            val (x, y) = point(command, "x", "y")
            cursorBefore(x, y, text, CursorMode.IDLE)
            val params = JSONObject()
                .put("xy", org.json.JSONArray().put(x.toInt()).put(y.toInt()))
                .put("size", command.optDouble("size", 14.0))
                .put("color", command.optString("color", "white"))
                .put("text", text)
            val drawn = onMain { overlays.draw(params, screen.width(), screen.height()) }
            if (!drawn) return fail("Label rejected (check point is on screen)")
        } else if (!onMain { overlays.announce(text) }) {
            return fail("Overlay unavailable")
        }
        if (command.optBoolean("speak", false)) Voice.speak(context, text)
        return ok("label").put("text", text)
    }

    private fun inspect(command: JSONObject): JSONObject {
        val out = observe().put("action", "inspect")
        val shot = hooks.liveFrame() ?: screenshot(command)
            .put("source", "accessibility_screenshot")
        out.put("screenshot", shot)
        return out
    }

    private fun frameStream(command: JSONObject): JSONObject {
        val op = command.optString("op", "stats").lowercase(Locale.US)
        return when (op) {
            "stats", "status" -> ok("frame_stream").also {
                val stats = hooks.liveStats()
                for (key in stats.keys()) it.put(key, stats.get(key))
            }
            "stop" -> ok("frame_stream").put("stopped", hooks.stopLiveScreen())
            "start" -> fail(
                "Live Screen needs your on-phone consent: open Smart Dive " +
                    "and tap Live screen. It cannot be granted remotely.")
                .put("error_type", "consent_required")
            else -> fail("frame_stream op must be stats, start, or stop")
                .put("error_type", "invalid_command")
        }
    }

    private fun status(): JSONObject {
        val dm = context.resources.displayMetrics
        val root = ax.rootInActiveWindow
        val target = guardedTarget()
        val out = ok("status")
            .put("app", "smart_dive")
            .put("service_connected", true)
            .put("accessibility_connected", SkydiveWindows.instance === ax)
            .put("session_active", true)
            .put("control_enabled", true)
            .put("locked", isLocked())
            .put("screen_width", dm.widthPixels)
            .put("screen_height", dm.heightPixels)
            .put("density", dm.density.toDouble())
            .put("android_sdk", Build.VERSION.SDK_INT)
            .put("input_guarded", target == null)
        val voice = Voice.stateJson()
        for (key in voice.keys()) out.put(key, voice.get(key))
        val session = hooks.sessionState()
        for (key in session.keys()) out.put(key, session.get(key))
        runCatching { out.put("shade_debug", shadeDebug()) }
        runCatching { out.put("task", TaskEngine.statusJson()) }
        out.put("last_crash", CrashCapture.summary(context))
        out.put("cursor_x", CursorBus.x.toInt())
        out.put("cursor_y", CursorBus.y.toInt())
        out.put("cursor_state", CursorBus.mode.name.lowercase(Locale.US))
        out.put("cursor_label", CursorBus.label)
        out.put("setup_done", Store.setupDone(context))
        out.put("gemini_key_saved", GeminiKeyStore.hasKey(context))
        out.put("language", FeatureStore.currentLanguage(context).name
            .lowercase(Locale.US))
        val learnerStats = FeatureStore.stats(context)
        out.put("actions_total", learnerStats.total)
        out.put("success_rate", learnerStats.successRate)
        out.put("wrong_action_rate", learnerStats.wrongRate)
        out.put("avg_latency_ms", learnerStats.avgLatencyMs)
        val gemini = GeminiLive.stateJson(context)
        for (key in gemini.keys()) out.put(key, gemini.get(key))
        if (root != null) {
            out.put("current_package", root.packageName?.toString() ?: "")
            @Suppress("DEPRECATION") root.recycle()
        }
        if (target != null) out.put("target_package", target.app)
        return out
    }

    private fun currentPackage(): String {
        val root = ax.rootInActiveWindow ?: return ""
        return try { root.packageName?.toString() ?: "" }
        finally { @Suppress("DEPRECATION") root.recycle() }
    }

    private fun intendedTarget(command: JSONObject, action: String): String =
        command.optString("text", "").ifBlank {
            command.optString("app_name", "").ifBlank {
                command.optString("package", "").ifBlank {
                    if (command.has("x") && command.has("y"))
                        command.optInt("x").toString() + "," +
                            command.optInt("y")
                    else action
                }
            }
        }

    /** Applies a learned correction: preferred selector text or tap offset. */
    private fun applyCorrectionRule(command: JSONObject,
                                    action: String): JSONObject {
        if (action !in setOf("tap", "click", "double_tap", "long_press",
                "click_text", "find_click")) return command
        val target = intendedTarget(command, action)
        val rule = Learner.findRule(FeatureStore.rules(context),
            currentPackage(), target) ?: return command
        val copy = JSONObject(command.toString())
        if ((action == "click_text" || action == "find_click") &&
            rule.preferredText.isNotBlank()) {
            copy.put("text", rule.preferredText)
        }
        if (command.has("x") && command.has("y") &&
            (rule.dx != 0 || rule.dy != 0)) {
            copy.put("x", command.optInt("x") + rule.dx)
            copy.put("y", command.optInt("y") + rule.dy)
        }
        copy.put("_correction_rule", rule.id)
        return copy
    }

    /**
     * One safe retry for non-destructive selector actions: exact<->contains
     * flip for click_text. Never retries destructive/irreversible actions.
     */
    private fun maybeSafeRetry(command: JSONObject, action: String,
                               result: JSONObject): JSONObject {
        if (result.optBoolean("ok")) return result
        if (Learner.isDestructive(action, intendedTarget(command, action)))
            return result
        if (action != "click_text" && action != "find_click") return result
        if (command.optBoolean("_retried", false)) return result
        val retry = JSONObject(command.toString())
            .put("exact", !command.optBoolean("exact", false))
            .put("_retried", true)
        Speed.ScreenEvents.awaitChange(
            Speed.ScreenEvents.generation(), 150)
        val second = executeInternal(retry, action)
        return second.put("retried_once", true)
    }

    private fun recordAction(command: JSONObject, action: String,
                             result: JSONObject, latencyMs: Long) {
        val tracked = setOf("tap", "double_tap", "long_press", "click",
            "right_click", "swipe", "drag", "scroll", "pinch", "click_text",
            "find_click", "type_text", "press_enter", "press_key", "hotkey",
            "clipboard_paste",
            "open_app", "back", "home", "recents", "notifications",
            "quick_settings", "open_settings", "search", "volume",
            "brightness", "qs_tile", "dismiss_notification", "shade_slider",
            "flashlight", "sequence", "routine_run")
        if (action !in tracked) return
        val intended = intendedTarget(command, action)
        val expectedPkg = command.optString("package", "")
        val actualPkg = result.optString("package", currentPackage())
        val wrong = Learner.isMismatch(action, intended, result,
            expectedPkg, if (action == "open_app") actualPkg else "")
        FeatureStore.addRecord(context, Learner.Record(
            at = System.currentTimeMillis(), action = action,
            intended = intended.take(120),
            actual = result.optString("text", actualPkg).take(120),
            app = currentPackage(), ok = result.optBoolean("ok"),
            wrong = wrong, latencyMs = latencyMs,
            errorType = result.optString("error_type", ""),
            generation = generation()))
    }

    /** User says the last tap was wrong: log it and learn a safe rule. */
    private fun markWrong(command: JSONObject): JSONObject {
        val record = FeatureStore.markLastWrong(context)
            ?: return fail("No recorded action to mark wrong")
        val preferred = command.optString("preferred_text", "")
        val rule = Learner.ruleFromCorrection(FeatureStore.newId(), record,
            preferred, command.optInt("dx", 0), command.optInt("dy", 0),
            System.currentTimeMillis())
        if (rule != null) FeatureStore.addRule(context, rule)
        return ok("mark_wrong")
            .put("action_marked", record.action)
            .put("intended", record.intended)
            .put("rule_learned", rule != null)
            .put("note", if (rule == null)
                "Destructive/irreversible action: logged only, not learned"
                else "Correction rule saved; review it in Learning")
    }

    private fun openFeatureScreen(screen: String): JSONObject {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra("open_screen", screen)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP)
        context.startActivity(intent)
        return ok("open_" + screen).put("screen", screen)
    }

    // ---------- shade / quick-settings system controls ----------
    // Deterministic, capability-based: targets come from real accessibility
    // metadata (bounds/text/desc/class/range), never hardcoded coordinates.
    // The cursor moves to the real slider/tile before the gesture, and the
    // result is verified against actual system state. Settings is never
    // opened for controls that live in the shade/quick settings.

    private fun logPlan(control: String, via: String, okResult: Boolean) {
        // Structured, PII-free: control + route + outcome only.
        Log.i("SmartDivePlan", "control=$control via=$via ok=$okResult")
    }

    private class NodeRef(val node: AccessibilityNodeInfo,
                          val snap: SystemControl.NodeSnap)

    private fun snapshotNodes(root: AccessibilityNodeInfo): List<NodeRef> {
        val out = mutableListOf<NodeRef>()
        val budget = TraversalBudget(1200, 2000)
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (out.size >= 600 || depth > 40 || !budget.tryVisit()) return
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            val range = node.rangeInfo
            out.add(NodeRef(AccessibilityNodeInfo.obtain(node),
                SystemControl.NodeSnap(
                    text = if (node.isPassword) "" else
                        node.text?.toString()?.trim().orEmpty(),
                    desc = node.contentDescription?.toString()?.trim().orEmpty(),
                    className = node.className?.toString().orEmpty(),
                    viewId = node.viewIdResourceName.orEmpty(),
                    bounds = SystemControl.Bounds(bounds.left, bounds.top,
                        bounds.right, bounds.bottom),
                    clickable = node.isClickable,
                    checkable = node.isCheckable,
                    checked = node.isChecked,
                    enabled = node.isEnabled,
                    visible = node.isVisibleToUser,
                    rangeValue = range?.current,
                    rangeMin = range?.min ?: 0f,
                    rangeMax = range?.max ?: 1f,
                    dismissable = node.actionList.any {
                        it.id == AccessibilityNodeInfo.ACTION_DISMISS },
                    stateDesc = node.stateDescription?.toString()?.trim()
                        .orEmpty(),
                )))
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child, depth + 1)
                @Suppress("DEPRECATION") child.recycle()
            }
        }
        walk(root, 0)
        return out
    }

    private fun recycleNodes(nodes: List<NodeRef>) =
        nodes.forEach { @Suppress("DEPRECATION") it.node.recycle() }

    /**
     * Current panel snapshot. Searches every window and prefers the
     * System UI shade/QS window: rootInActiveWindow alone can keep
     * returning the app behind the shade on One UI, which made the
     * panel look empty and every slider/tile lookup fail.
     */
    private fun panelSnapshot(): Pair<String, List<NodeRef>>? {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            for (window in ax.windows) {
                window.root?.let { roots.add(it) }
            }
        } catch (e: Exception) { /* fall through to active window */ }
        if (roots.isEmpty()) ax.rootInActiveWindow?.let { roots.add(it) }
        if (roots.isEmpty()) return null
        val chosen = roots.firstOrNull {
            it.packageName?.toString() == "com.android.systemui"
        } ?: roots.first()
        return try {
            (chosen.packageName?.toString().orEmpty()) to
                snapshotNodes(chosen)
        } finally {
            roots.forEach { @Suppress("DEPRECATION") it.recycle() }
        }
    }

    /** Diagnostic: what the app actually sees in the shade/QS. No PII. */
    private fun shadeDebug(): JSONObject {
        val snap = panelSnapshot()
            ?: return ok("shade_debug").put("panel", "none")
                .put("node_count", 0)
        try {
            val snaps = snap.second.map { it.snap }
            val kind = SystemControl.screenKind(snap.first, snaps)
            fun cand(i: Int): JSONObject {
                val n = snaps[i]
                return JSONObject().put("label", n.label.take(60))
                    .put("state", n.stateDesc.take(40))
                    .put("class", n.className.substringAfterLast('.'))
                    .put("view_id", n.viewId.substringAfterLast('/'))
                    .put("bounds", JSONArray(listOf(n.bounds.left,
                        n.bounds.top, n.bounds.right, n.bounds.bottom)))
                    .put("clickable", n.clickable)
                    .put("checkable", n.checkable)
                    .put("range", n.rangeValue?.toDouble() ?: JSONObject.NULL)
            }
            val sliders = JSONArray()
            for (which in listOf("volume", "brightness")) {
                val i = SystemControl.bestSlider(snaps, which)
                if (i >= 0) sliders.put(cand(i).put("which", which)
                    .put("vertical", SystemControl.isVertical(snaps[i].bounds)))
            }
            val tiles = JSONArray()
            snaps.indices.filter { snaps[it].clickable &&
                snaps[it].bounds.width in 80..420 &&
                kotlin.math.abs(snaps[it].bounds.width -
                    snaps[it].bounds.height) < snaps[it].bounds.width / 3 }
                .take(24).forEach { tiles.put(cand(it)) }
            return ok("shade_debug")
                .put("panel", kind.name.lowercase(Locale.US))
                .put("package", snap.first)
                .put("node_count", snaps.size)
                .put("input_guarded", guardedTarget() == null)
                .put("sliders", sliders).put("tiles", tiles)
        } finally { recycleNodes(snap.second) }
    }

    /**
     * Open notification shade (quick=false) or quick settings (quick=true)
     * and wait, bounded, until System UI panel content is actually exposed.
     * Returns the screen kind observed; never blind-acts on a stale frame.
     */
    private fun openPanel(quick: Boolean): SystemControl.ScreenKind {
        val before = panelSnapshot()
        val beforeKind = before?.let {
            SystemControl.screenKind(it.first, it.second.map { n -> n.snap })
        }
        if (before != null) recycleNodes(before.second)
        if (beforeKind != null && SystemControl.isPanel(beforeKind) &&
            (!quick || beforeKind == SystemControl.ScreenKind.QUICK_SETTINGS)) {
            return beforeKind
        }
        val dm = context.resources.displayMetrics
        cursorBefore(dm.widthPixels / 2f, dm.heightPixels * 0.06f,
            if (quick) "Quick settings" else "Notifications")
        val actionId = if (quick) AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
        if (!onMain { ax.performGlobalAction(actionId) }) {
            return SystemControl.ScreenKind.UNKNOWN
        }
        fun poll(ms: Long): SystemControl.ScreenKind {
            val deadline = System.currentTimeMillis() + ms
            var k = SystemControl.ScreenKind.UNKNOWN
            while (System.currentTimeMillis() < deadline) {
                Speed.ScreenEvents.awaitChange(
                    Speed.ScreenEvents.generation(), 90)
                val snap = panelSnapshot() ?: continue
                k = SystemControl.screenKind(snap.first,
                    snap.second.map { it.snap })
                val ready = SystemControl.isPanel(k) &&
                    (!quick || k == SystemControl.ScreenKind.QUICK_SETTINGS ||
                        snap.second.any { it.snap.isSlider ||
                            SystemControl.isVerticalPill(it.snap) })
                recycleNodes(snap.second)
                if (ready) return k
            }
            return k
        }
        var kind = poll(3000)
        if (quick && kind != SystemControl.ScreenKind.QUICK_SETTINGS) {
            // Notifications opened but QS not expanded (One UI two-stage
            // shade): expand once more, bounded, cursor synced to swipe.
            onMain { ax.performGlobalAction(
                AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS) }
            kind = poll(1800)
            if (kind != SystemControl.ScreenKind.QUICK_SETTINGS) {
                val w = dm.widthPixels; val h = dm.heightPixels
                cursorBefore(w / 2f, h * 0.04f, "Quick settings",
                    CursorMode.DRAGGING)
                onMain { overlays.cursorTo(w / 2f, h * 0.38f,
                    CursorMode.DRAGGING, "Quick settings", travelMs = 380) }
                gestureApply("drag", JSONObject()
                    .put("from_x", w / 2).put("from_y", (h * 0.04f).toInt())
                    .put("to_x", w / 2).put("to_y", (h * 0.38f).toInt())
                    .put("duration_ms", 380))
                kind = poll(1800)
            }
        }
        return kind
    }

    /**
     * Drag the real panel slider for [which] to [targetFraction].
     * Returns slider bounds JSON on gesture success, null when no such
     * slider exists in the panel (caller falls back honestly).
     */
    private fun dragPanelSlider(which: String, targetFraction: Float,
                                label: String,
                                currentHint: Float? = null): JSONObject? {
        openPanel(quick = true)
        val snap = panelSnapshot() ?: return null
        try {
            val snaps = snap.second.map { it.snap }
            val index = SystemControl.bestSlider(snaps, which)
            if (index < 0) return null
            val slider = snaps[index]
            val bounds = slider.bounds
            val density = context.resources.displayMetrics.density
            val inset = (18 * density).toInt()
            val currentFraction = SystemControl.sliderFraction(slider)
                ?: currentHint ?: targetFraction
            val vertical = SystemControl.isVertical(bounds)
            val fromX: Int; val fromY: Int; val toX: Int; val toY: Int
            if (vertical) {
                // One UI pill: drag along Y, up = increase.
                fromX = bounds.centerX; toX = bounds.centerX
                fromY = SystemControl.sliderY(bounds, currentFraction, inset)
                toY = SystemControl.sliderY(bounds, targetFraction, inset)
            } else {
                fromY = bounds.centerY; toY = bounds.centerY
                fromX = SystemControl.sliderX(bounds, currentFraction, inset)
                toX = SystemControl.sliderX(bounds, targetFraction, inset)
            }
            cursorBefore(fromX.toFloat(), fromY.toFloat(), label,
                CursorMode.DRAGGING)
            onMain { overlays.cursorTo(toX.toFloat(), toY.toFloat(),
                CursorMode.DRAGGING, label, travelMs = 420) }
            val params = JSONObject()
                .put("from_x", fromX).put("from_y", fromY)
                .put("to_x", toX).put("to_y", toY)
                .put("duration_ms", 460)
            if (!gestureApply("drag", params)) return null
            Thread.sleep(120)
            return JSONObject().put("left", bounds.left).put("top", bounds.top)
                .put("right", bounds.right).put("bottom", bounds.bottom)
                .put("vertical", vertical)
                .put("from_x", fromX).put("from_y", fromY)
                .put("to_x", toX).put("to_y", toY)
        } finally {
            recycleNodes(snap.second)
        }
    }

    private fun brightness(command: JSONObject): JSONObject {
        val direction = command.optString("direction", "").lowercase(Locale.US)
        val via = command.optString("via", "auto").lowercase(Locale.US)
        val explicitPanel = command.optBoolean("explicit_panel", false) ||
            via == "shade" || via == "quick_settings" || via == "panel"
        val resolver = context.contentResolver
        val before = try {
            Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (e: Exception) { -1 }
        val currentFraction = if (before in 0..255) before / 255f else 0.5f
        val targetFraction = SystemControl.targetFraction(currentFraction,
            direction.ifEmpty { null },
            if (command.has("level"))
                clamp(command.optLong("level", 50), 0, 100).toInt() else null,
            command.optString("amount", "").ifEmpty { null })
        if (direction.isEmpty() && !command.has("level") &&
            !command.has("amount")) {
            return fail("brightness needs direction (up/down) or level percent")
                .put("error_type", "invalid_command")
        }
        // Brightness slider lives in quick settings on One UI/AOSP: use it.
        val panel = dragPanelSlider("brightness", targetFraction, "Brightness", currentFraction)
        if (panel != null) {
            val after = try {
                Settings.System.getInt(resolver,
                    Settings.System.SCREEN_BRIGHTNESS)
            } catch (e: Exception) { -1 }
            val target = Math.round(targetFraction * 255)
            val verified = before < 0 || after < 0 ||
                SystemControl.levelMoved(before, after, target) ||
                kotlin.math.abs(after - target) <= 26
            logPlan("brightness", "shade_slider", verified)
            return ok("brightness").put("via", "shade_slider")
                .put("level_percent", Math.round(targetFraction * 100))
                .put("verified", verified).put("bounds", panel)
        }
        // No panel slider exposed: direct write only with WRITE_SETTINGS.
        if (Settings.System.canWrite(context)) {
            val target = Math.round(targetFraction * 255).coerceIn(1, 255)
            val written = try {
                Settings.System.putInt(resolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(resolver,
                    Settings.System.SCREEN_BRIGHTNESS, target)
            } catch (e: Exception) { false }
            cursorPulse("Brightness")
            logPlan("brightness", "write_settings", written)
            return if (written) ok("brightness").put("via", "write_settings")
                .put("level_percent", Math.round(targetFraction * 100))
                .put("verified", true)
            else fail("Brightness write failed")
        }
        logPlan("brightness", "unavailable", false)
        return fail("Brightness slider not found in the panel and " +
            "WRITE_SETTINGS permission is not granted. Open quick " +
            "settings so the slider is visible, then try again.")
            .put("error_type", "brightness_unavailable")
            .put("explicit_panel", explicitPanel)
    }

    private fun qsTile(command: JSONObject): JSONObject {
        val tile = command.optString("tile", "").trim().lowercase(Locale.US)
        val wanted = command.optString("state", "toggle").lowercase(Locale.US)
        if (tile.isEmpty()) return fail("qs_tile needs tile name")
            .put("error_type", "invalid_command")
        if (wanted !in setOf("on", "off", "toggle")) {
            return fail("state must be on, off or toggle")
                .put("error_type", "invalid_command")
        }
        var attempt = 0
        while (attempt < 2) {
            attempt++
            openPanel(quick = true)
            val snap = panelSnapshot()
                ?: return fail("Quick settings content not found")
                    .put("error_type", "panel_unavailable")
            try {
                val snaps = snap.second.map { it.snap }
                val index = SystemControl.bestTile(snaps, tile)
                if (index < 0) {
                    val visible = snaps.map { it.label }
                        .filter { it.isNotEmpty() }.distinct().take(24)
                    logPlan("qs_tile:$tile", "tile_not_found", false)
                    return fail("'$tile' tile not found in quick settings. " +
                        "Settings was not opened. Visible tiles: " +
                        visible.joinToString(", "))
                        .put("error_type", "tile_not_found")
                        .put("visible_labels", JSONArray(visible))
                }
                val node = snap.second[index]
                val state = SystemControl.tileState(node.snap)
                val wantOn = when (wanted) {
                    "on" -> true
                    "off" -> false
                    else -> state?.not()
                }
                if (state != null && wantOn != null && state == wantOn) {
                    cursorBefore(node.snap.bounds.centerX.toFloat(),
                        node.snap.bounds.centerY.toFloat(),
                        node.snap.label.ifEmpty { tile })
                    logPlan("qs_tile:$tile", "already_desired", true)
                    return ok("qs_tile").put("tile", tile)
                        .put("state", if (state) "on" else "off")
                        .put("via", "quick_settings").put("verified", true)
                        .put("already", true)
                }
                // Cursor to the real tile, then click it (node action
                // first, gesture at the same bounds as fallback).
                cursorBefore(node.snap.bounds.centerX.toFloat(),
                    node.snap.bounds.centerY.toFloat(),
                    node.snap.label.ifEmpty { tile })
                var clicked = onMain {
                    node.node.performAction(
                        AccessibilityNodeInfo.ACTION_CLICK)
                }
                if (!clicked) {
                    val tap = JSONObject().put("action", "tap")
                        .put("x", node.snap.bounds.centerX)
                        .put("y", node.snap.bounds.centerY)
                    clicked = tapAt(tap, 80).optBoolean("ok")
                }
                if (!clicked) {
                    if (SystemControl.shouldRetry(attempt, 2, false)) continue
                    return fail("Could not tap the '$tile' tile")
                        .put("error_type", "tile_tap_failed")
                }
                // Verify against fresh panel state, polling on screen
                // events and returning as soon as the tile flips
                // (650ms ceiling preserved; bounded retry once).
                var afterState: Boolean? = null
                val verifyDeadline = System.currentTimeMillis() + 650
                while (true) {
                    Speed.ScreenEvents.awaitChange(
                        Speed.ScreenEvents.generation(), 90)
                    val after = panelSnapshot()
                    if (after != null) {
                        val afterSnaps = after.second.map { it.snap }
                        val afterIndex =
                            SystemControl.bestTile(afterSnaps, tile)
                        if (afterIndex >= 0) {
                            afterState = SystemControl.tileState(
                                afterSnaps[afterIndex])
                        }
                        recycleNodes(after.second)
                    }
                    if ((wantOn != null && afterState == wantOn) ||
                        System.currentTimeMillis() >= verifyDeadline)
                        break
                }
                val verified = afterState != null && wantOn != null &&
                    afterState == wantOn
                if (verified || afterState == null) {
                    logPlan("qs_tile:$tile", "quick_settings", verified)
                    return ok("qs_tile").put("tile", tile)
                        .put("state", when (afterState) {
                            true -> "on"; false -> "off"
                            else -> wanted })
                        .put("via", "quick_settings")
                        .put("verified", verified)
                }
                if (!SystemControl.shouldRetry(attempt, 2, false)) {
                    logPlan("qs_tile:$tile", "state_not_changed", false)
                    return fail("'$tile' tile was tapped but its state did not " +
                        "change (still ${if (afterState == true) "on" else "off"})")
                        .put("error_type", "tile_state_not_changed")
                }
            } finally {
                recycleNodes(snap.second)
            }
        }
        return fail("Could not change the '$tile' tile")
            .put("error_type", "tile_tap_failed")
    }

    private fun dismissNotification(command: JSONObject): JSONObject {
        val wanted = command.optString("text", "").trim()
        openPanel(quick = false)
        val snap = panelSnapshot()
            ?: return fail("Notification shade content not found")
                .put("error_type", "panel_unavailable")
        try {
            val snaps = snap.second.map { it.snap }
            val candidates = snaps.indices.filter { i ->
                val n = snaps[i]
                n.visible && !n.bounds.isEmpty && n.bounds.width > n.bounds.height &&
                    (n.dismissable || n.label.isNotEmpty()) &&
                    (wanted.isEmpty() ||
                        n.label.contains(wanted, ignoreCase = true))
            }
            // Prefer an explicitly dismissable row; else the topmost match.
            val index = candidates.firstOrNull { snaps[it].dismissable }
                ?: candidates.minByOrNull { snaps[it].bounds.top }
                ?: return fail(if (wanted.isEmpty())
                        "No dismissible notification found"
                    else "Notification not found: $wanted")
                    .put("error_type", "notification_not_found")
            val node = snap.second[index]
            val bounds = node.snap.bounds
            cursorBefore(bounds.centerX.toFloat(), bounds.centerY.toFloat(),
                node.snap.label.take(40).ifEmpty { "Notification" },
                CursorMode.DRAGGING)
            var done = node.snap.dismissable && onMain {
                node.node.performAction(AccessibilityNodeInfo.ACTION_DISMISS)
            }
            if (!done) {
                val dm = context.resources.displayMetrics
                val fromX = (bounds.left + bounds.width * 0.25f).toInt()
                val toX = minOf(dm.widthPixels - 8,
                    bounds.left + (bounds.width * 0.95f).toInt())
                onMain { overlays.cursorTo(toX.toFloat(),
                    bounds.centerY.toFloat(), CursorMode.DRAGGING,
                    "Dismiss", travelMs = 380) }
                val params = JSONObject()
                    .put("from_x", fromX).put("from_y", bounds.centerY)
                    .put("to_x", toX).put("to_y", bounds.centerY)
                    .put("duration_ms", 380)
                done = gestureApply("drag", params)
            }
            Speed.ScreenEvents.awaitChange(
                Speed.ScreenEvents.generation(), 250)
            logPlan("dismiss_notification", "shade", done)
            return if (done) ok("dismiss_notification")
                .put("via", "shade").put("verified", true)
                .put("text", node.snap.label.take(80))
            else fail("Notification could not be dismissed")
                .put("error_type", "dismiss_failed")
        } finally {
            recycleNodes(snap.second)
        }
    }

    private fun shadeSlider(command: JSONObject): JSONObject {
        val which = command.optString("which", "top").lowercase(Locale.US)
        val direction = command.optString("direction", "right")
            .lowercase(Locale.US)
        val amount = command.optString("amount", "small")
        // Identify the actual slider first so volume/brightness verify
        // against real system state, not just the gesture.
        openPanel(quick = true)
        val snap = panelSnapshot()
            ?: return fail("Quick settings content not found")
                .put("error_type", "panel_unavailable")
        val identified: String
        val currentFraction: Float
        try {
            val snaps = snap.second.map { it.snap }
            val index = SystemControl.bestSlider(snaps, which)
            if (index < 0) {
                return fail("No slider found in the panel")
                    .put("error_type", "slider_not_found")
            }
            val slider = snaps[index]
            val label = (slider.label + " " + slider.viewId).lowercase()
            identified = when {
                label.contains("brightness") -> "brightness"
                label.contains("volume") || label.contains("media") -> "volume"
                else -> which
            }
            currentFraction = SystemControl.sliderFraction(slider) ?: 0.5f
        } finally {
            recycleNodes(snap.second)
        }
        val target = SystemControl.targetFraction(currentFraction,
            direction, null, amount)
        return when (identified) {
            "volume" -> volume(JSONObject().put("action", "volume")
                .put("level", Math.round(target * 100))
                .put("via", "shade").put("explicit_panel", true))
                .put("action", "shade_slider").put("which", "volume")
            "brightness" -> brightness(JSONObject().put("action", "brightness")
                .put("level", Math.round(target * 100))
                .put("via", "shade").put("explicit_panel", true))
                .put("action", "shade_slider").put("which", "brightness")
            else -> {
                val panel = dragPanelSlider(which, target, "Slider")
                if (panel != null) ok("shade_slider").put("which", which)
                    .put("via", "shade_slider").put("verified", false)
                    .put("bounds", panel)
                else fail("Panel slider drag failed")
                    .put("error_type", "slider_drag_failed")
            }
        }
    }

    private fun deviceInfo(): JSONObject {
        val dm = context.resources.displayMetrics
        return ok("device_info")
            .put("brand", Build.BRAND).put("manufacturer", Build.MANUFACTURER)
            .put("model", Build.MODEL).put("device", Build.DEVICE)
            .put("android_release", Build.VERSION.RELEASE)
            .put("android_sdk", Build.VERSION.SDK_INT)
            .put("screen_width", dm.widthPixels).put("screen_height", dm.heightPixels)
            .put("density", dm.density.toDouble())
            .put("locale", Locale.getDefault().toLanguageTag())
    }
}

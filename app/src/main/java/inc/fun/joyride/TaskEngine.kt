package inc.`fun`.joyride

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Phase-1 complex-task engine: planner -> executor -> verifier loop.
 *
 * The planner is a Gemini text/vision model called over REST with the
 * user's own key (generateContent). Execution goes only through the
 * existing dispatch tools (cursor glide + window guards included).
 * Verification is deterministic first (package/text/checked state from
 * the accessibility tree); the model is asked only when that is
 * inconclusive. Recovery is bounded: one step retry, one replan, then
 * an honest stop with a progress summary. Risky steps pause for explicit
 * user confirmation (voice yes/no or the in-app buttons) and are never
 * auto-sent. Cancellation: voice "ruk jao", the Stop button, or session
 * end. No screen text or message content is logged or stored in traces.
 */
internal object TaskEngine {
    enum class Phase { IDLE, PLANNING, RUNNING, AWAITING_CONFIRM,
        DONE, FAILED, CANCELLED }

    data class LogEntry(val at: Long, val text: String)

    @Volatile var phase: Phase = Phase.IDLE
        private set
    @Volatile var goal: String = ""
        private set
    @Volatile var stepIndex: Int = 0
        private set
    @Volatile var stepTotal: Int = 0
        private set
    @Volatile var currentStep: String = ""
        private set
    @Volatile var confirmPrompt: String = ""
        private set
    @Volatile var lastSummary: String = ""
        private set

    private val logEntries = mutableListOf<LogEntry>()
    private val cancelled = AtomicBoolean(false)
    private val confirmAnswer = AtomicBoolean(false)
    private val confirmGiven = AtomicBoolean(false)
    private val pool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "smartdive-task").apply { isDaemon = true } }
    private val listeners = mutableSetOf<() -> Unit>()

    /** Dispatch executor (ClaudeCommands internal path), set by session. */
    @Volatile var executor: ((JSONObject) -> JSONObject)? = null

    /** Read-only observation executor (ui_tree/screenshot) that does
     *  not queue behind the dispatch lock, so tree + screenshot can
     *  run concurrently. Falls back to [executor]. */
    @Volatile var observeExecutor: ((JSONObject) -> JSONObject)? = null

    private val planCache = Speed.PlanCache()
    @Volatile private var timing: Speed.Timing = Speed.Timing()
    @Volatile private var taskStartedAt: Long = 0
    @Volatile private var currentSkillKey: String = ""
    private val observePool = Executors.newCachedThreadPool { r ->
        Thread(r, "task-observe").apply { isDaemon = true } }

    fun addListener(l: () -> Unit) = synchronized(listeners) { listeners.add(l) }
    fun removeListener(l: () -> Unit) = synchronized(listeners) { listeners.remove(l) }
    private fun notifyChanged() {
        val copy = synchronized(listeners) { listeners.toList() }
        copy.forEach { runCatching { it() } }
        ClaudeForeground.notifyChanged()
    }

    fun isRunning() = phase == Phase.PLANNING || phase == Phase.RUNNING ||
        phase == Phase.AWAITING_CONFIRM

    fun log(): List<LogEntry> = synchronized(logEntries) { logEntries.toList() }

    private fun addLog(text: String) {
        synchronized(logEntries) {
            logEntries.add(LogEntry(System.currentTimeMillis(), text.take(200)))
            while (logEntries.size > 120) logEntries.removeAt(0)
        }
        Log.i("SmartDiveTask", "task: " + text.take(120))
        notifyChanged()
    }

    fun statusJson(): JSONObject = JSONObject()
        .put("ok", true).put("action", "task_status")
        .put("phase", phase.name.lowercase(Locale.US))
        .put("goal", goal).put("step", stepIndex).put("steps", stepTotal)
        .put("current_step", currentStep)
        .put("confirm_prompt", confirmPrompt)
        .put("summary", lastSummary)
        .put("timing", timing.summary(
                if (taskStartedAt > 0)
                    System.currentTimeMillis() - taskStartedAt else 0))
            .put("plan_cache_size", planCache.size())
            .put("log", JSONArray().also { a ->
            log().takeLast(30).forEach {
                a.put(JSONObject().put("at", it.at).put("text", it.text)) } })

    /** Start a complex task asynchronously. Returns immediately. */
    @Volatile private var plannerHint: String = ""

    fun start(context: Context, rawGoal: String,
              hint: String = "", skillKey: String = ""): JSONObject {
        val g = rawGoal.trim()
        if (g.isEmpty()) return JSONObject().put("ok", false)
            .put("error", "complex_task needs a goal")
        if (isRunning()) return JSONObject().put("ok", false)
            .put("error", "A task is already running: $goal")
            .put("error_type", "task_busy")
        if (executor == null) return JSONObject().put("ok", false)
            .put("error", "Start a session first, then ask again.")
            .put("error_type", "no_session")
        if (!GeminiKeyStore.hasKey(context) &&
            Speed.fastPathPlan(g) == null) return JSONObject()
            .put("ok", false)
            .put("error", "Add your free Gemini API key in setup first.")
            .put("error_type", "gemini_key_missing")
        goal = g; plannerHint = hint
        currentSkillKey = skillKey
        timing = Speed.Timing()
        taskStartedAt = System.currentTimeMillis()
        currentStep = "Planning\u2026"
        stepIndex = 0; stepTotal = 0; currentStep = ""
        confirmPrompt = ""; lastSummary = ""
        cancelled.set(false); confirmGiven.set(false)
        phase = Phase.PLANNING
        synchronized(logEntries) { logEntries.clear() }
        addLog("Planning: $g")
        // Instant perceived ack: progress card is already showing
        // (phase PLANNING + notify via addLog); speak right away so
        // there is never a silent wait while planning runs.
        speak(context, "On it.", "Kar raha hoon.", "Karat bani.")
        val app = context.applicationContext
        pool.execute { runTask(app, g) }
        return JSONObject().put("ok", true).put("action", "complex_task")
            .put("started", true).put("goal", g)
            .put("note", "Task started. Progress is spoken and shown; " +
                "say ruk jao or tap Stop task to cancel.")
    }

    fun cancel(reason: String = "Cancelled by user"): Boolean {
        if (!isRunning()) return false
        cancelled.set(true)
        confirmGiven.set(true) // unblock a waiting confirmation
        addLog(reason)
        return true
    }

    /** Answer a pending risky-step confirmation. */
    fun confirm(approved: Boolean): Boolean {
        if (phase != Phase.AWAITING_CONFIRM) return false
        confirmAnswer.set(approved)
        confirmGiven.set(true)
        addLog(if (approved) "Confirmed by user" else "Declined by user")
        return true
    }

    // ---------- observation ----------

    private fun dispatch(command: JSONObject): JSONObject {
        val exec = executor ?: return JSONObject().put("ok", false)
            .put("error", "No session")
        return runCatching { exec(command) }.getOrElse {
            JSONObject().put("ok", false).put("error", it.message ?: "error") }
    }

    @Volatile private var screenW = 0
    @Volatile private var screenH = 0

    private fun observeDispatch(command: JSONObject): JSONObject {
        val exec = observeExecutor ?: executor
            ?: return JSONObject().put("ok", false)
                .put("error", "No session")
        return runCatching { exec(command) }.getOrElse {
            JSONObject().put("ok", false).put("error", it.message ?: "error") }
    }

    private fun observe(maxNodes: Int = 180): TaskPlan.ScreenState? {
        val tree = observeDispatch(JSONObject().put("action", "ui_tree")
            .put("max_nodes", maxNodes))
        if (!tree.optBoolean("ok")) return null
        screenW = tree.optInt("screen_width")
        screenH = tree.optInt("screen_height")
        val nodes = tree.optJSONArray("nodes") ?: JSONArray()
        return TaskPlan.screenState(tree.optString("package"), nodes)
    }

    /** App-map first: a learned element is tapped only when it still
     *  verifies against the fresh index; a miss invalidates the entry
     *  and falls through to normal resolution. */
    private fun mapDispatch(context: Context, step: TaskPlan.Step,
                            before: TaskPlan.ScreenState): JSONObject? {
        val label = when (step.kind) {
            "tap_element" -> step.args.optString("label")
            "tap_text", "long_press_text" -> step.args.optString("text")
            else -> return null
        }
        if (label.isBlank() || before.packageName.isEmpty()) return null
        val sig = Phase2.screenSignature(before.packageName,
            before.elements)
        val entry = Phase2.lookupMap(Phase2Store.appMap(context),
            before.packageName, label, sig) ?: return null
        val fresh = Phase2.verifyMapEntry(entry, before.elements,
            screenW, screenH)
        if (fresh == null) {
            Phase2Store.invalidateMapEntry(context, entry.key)
            addLog("Learned spot for \"$label\" moved; re-finding it")
            return null
        }
        val action = if (step.kind == "long_press_text")
            "long_press" else "tap"
        return JSONObject().put("action", action)
            .put("x", fresh.centerX).put("y", fresh.centerY)
            .put("element_label", fresh.label)
            .put("element_index", fresh.index)
            .put("via_app_map", true)
    }

    private fun learnFromStep(context: Context, step: TaskPlan.Step,
                              before: TaskPlan.ScreenState,
                              command: JSONObject?) {
        if (command == null) return
        val index = command.optInt("element_index", -1)
        val el = before.elements.firstOrNull { it.index == index }
            ?: when (step.kind) {
                "tap_text", "long_press_text" ->
                    TaskPlan.resolveElement(before.elements, null,
                        step.args.optString("text"), "")
                "tap_element" -> TaskPlan.resolveElement(
                    before.elements,
                    if (step.args.has("index"))
                        step.args.optInt("index") else null,
                    step.args.optString("label"),
                    step.args.optString("role"))
                else -> null
            } ?: return
        Phase2Store.learnElement(context, before.packageName, el,
            screenW, screenH,
            Phase2.screenSignature(before.packageName, before.elements))
    }

    /** Screenshot JPEG base64 with element numbers drawn on, or null.
     *  Used only when the tree is sparse or verification is inconclusive. */
    private fun groundedFrame(screen: TaskPlan.ScreenState,
                              maxWidth: Int = 560,
                              quality: Int = 55): String? {
        val shot = observeDispatch(JSONObject().put("action", "screenshot")
            .put("max_width", maxWidth).put("quality", quality))
        val b64 = shot.optString("image_base64")
        if (!shot.optBoolean("ok") || b64.isEmpty()) return null
        return runCatching {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: return b64
            val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
            val scaleX = bmp.width.toFloat() /
                shot.optInt("screen_width", bmp.width).coerceAtLeast(1)
            val scaleY = bmp.height.toFloat() /
                shot.optInt("screen_height", bmp.height).coerceAtLeast(1)
            val canvas = Canvas(bmp)
            val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(255, 193, 7); style = Paint.Style.FILL }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK; textSize = 26f; isFakeBoldText = true }
            for (el in screen.elements.take(60)) {
                val x = el.centerX * scaleX; val y = el.centerY * scaleY
                canvas.drawCircle(x, y, 20f, circle)
                canvas.drawText(el.index.toString(), x - 8f, y + 9f, textPaint)
                val tag = el.label.ifEmpty { el.desc }.take(14)
                if (tag.isNotEmpty() && x + 24f < bmp.width - 90f) {
                    canvas.drawText(tag, x + 24f, y + 9f, textPaint)
                }
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
            bmp.recycle(); src.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrDefault(b64)
    }

    // ---------- planner REST ----------

    private class PlannerHttp(val code: Int, message: String) :
        Exception(message)

    private fun plannerCall(context: Context, prompt: String,
                            imageB64: String?): String {
        val key = GeminiKeyStore.load(context)
            ?: throw PlannerHttp(0, "Gemini API key missing")
        val configured = Store.plannerModel(context)
        val models = (listOf(configured) + TaskPlan.PLANNER_MODELS)
            .distinct()
        var lastError: Exception? = null
        for (model in models) {
            try {
                timing.plannerCalls++
                val text = generateContent(key, model, prompt, imageB64)
                Store.setPlannerModel(context, model)
                return text
            } catch (e: PlannerHttp) {
                lastError = e
                // Model unavailable for this key/region: try the next.
                if (e.code == 404 || e.code == 400) continue
                throw e
            }
        }
        throw lastError ?: PlannerHttp(0, "Planner unavailable")
    }

    private fun generateContent(key: String, model: String, prompt: String,
                                imageB64: String?): String {
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (!imageB64.isNullOrEmpty()) {
            parts.put(JSONObject().put("inline_data", JSONObject()
                .put("mime_type", "image/jpeg").put("data", imageB64)))
        }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject()
                .put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject()
                .put("temperature", 0.2)
                .put("maxOutputTokens", 1024)
                .put("responseMimeType", "application/json"))
        val url = URL("https://generativelanguage.googleapis.com" +
            "/v1beta/models/$model:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8_000; readTimeout = 45_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", key)
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream
                else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val hint = when (code) {
                    400 -> "Planner model rejected the request"
                    401, 403 -> "Gemini API key was rejected; check setup"
                    404 -> "Planner model $model not available for this key"
                    429 -> "Gemini free-tier rate limit hit; wait a minute"
                    else -> "Planner request failed (HTTP $code)"
                }
                throw PlannerHttp(code, hint)
            }
            return TaskPlan.responseText(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun plan(context: Context, goal: String,
                     screen: TaskPlan.ScreenState,
                     note: String,
                     prefetchedImage: String? = null): TaskPlan.Plan {
        val rules = FeatureStore.rules(context)
            .filter { it.enabled }
            .map { "${it.app}: prefer \"${it.preferredText}\" for ${it.target}" }
        val image = if (TaskPlan.needsScreenshotGrounding(
                screen.elements))
            prefetchedImage ?: groundedFrame(screen) else null
        val mapHints = Phase2Store.appMap(context)
            .filter { it.pkg == screen.packageName }
            .sortedByDescending { it.success }.take(12)
            .map { (it.label.ifEmpty { it.desc }) + " (" + it.role +
                ") @ " + "%.2f,%.2f".format(it.relCenterX, it.relCenterY) +
                " seen " + it.success + "x" }
        val fullNote = listOf(plannerHint, note)
            .filter { it.isNotEmpty() }.joinToString(" ")
        val prompt = TaskPlan.plannerPrompt(goal, screen, rules, fullNote,
            mapHints)
        val raw = plannerCall(context, prompt, image)
        return try {
            TaskPlan.parsePlan(raw)
        } catch (e: TaskPlan.PlanError) {
            // One repair retry with the validation error fed back.
            addLog("Plan invalid (${e.message}); asking planner to repair")
            val repair = prompt + "\nYour previous reply was invalid: " +
                e.message + ". Reply again with ONLY the corrected JSON object."
            TaskPlan.parsePlan(plannerCall(context, repair, image))
        }
    }

    // ---------- main loop ----------

    private fun speak(context: Context, en: String, hi: String, bh: String) {
        val lang = FeatureStore.currentLanguage(context)
        Voice.speak(context, LanguageDetector.reply(lang, en, hi, bh))
    }

    /** Event-driven settle: wake on accessibility window/content
     *  events, poll the tree at most every ~70ms as fallback, and
     *  return as soon as the step's expectation is visible (or the
     *  screen changed for expectation-free steps). Ceilings in
     *  [Speed.settleTimeoutMs] preserve the old failure behaviour;
     *  cancel is checked every slice. */
    private fun awaitSettle(step: TaskPlan.Step,
                            before: TaskPlan.ScreenState,
                            actionOk: Boolean): TaskPlan.ScreenState {
        if (!actionOk) return before // verdict is FAIL regardless
        if (step.kind == "wait" || step.kind == "wait_for") {
            return observe() ?: before
        }
        val started = System.currentTimeMillis()
        val deadline = started + Speed.settleTimeoutMs(
            step.kind, !step.expect.isEmpty())
        val minSettle = Speed.minSettleMs(step.kind)
        var gen = Speed.ScreenEvents.generation()
        var after = before
        while (true) {
            if (cancelled.get()) return after
            val elapsed = System.currentTimeMillis() - started
            if (elapsed >= minSettle) {
                after = observe(140) ?: after
                val verdict = Speed.localVerdict(step,
                    TaskPlan.verify(step.expect, before, after, true),
                    true)
                if (verdict == TaskPlan.Verdict.PASS) return after
                // Expectation-free + unchanged past the cap: let the
                // verify gating decide (model only if truly needed).
                if (step.expect.isEmpty() &&
                    elapsed >= Speed.settleTimeoutMs(step.kind, false))
                    return after
            }
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return after
            // Wake instantly on a screen event; 70ms poll fallback.
            Speed.ScreenEvents.awaitChange(gen, minOf(70L, left))
            gen = Speed.ScreenEvents.generation()
        }
    }

    /** Observe tree and (speculatively) a grounding screenshot in
     *  parallel; the frame is used only if the tree turns out sparse. */
    private fun observeWithFrame():
            Pair<TaskPlan.ScreenState?, String?> {
        if (observeExecutor == null) return observe() to null
        val frameFuture = observePool.submit<String?> {
            // Screenshot first at small size; numbers are drawn later
            // only when needed, so capture overlaps the tree walk.
            val shot = observeDispatch(JSONObject()
                .put("action", "screenshot")
                .put("max_width", 560).put("quality", 55))
            if (shot.optBoolean("ok"))
                shot.optString("image_base64").ifEmpty { null }
            else null
        }
        val screen = observe()
        val frame = if (screen != null &&
            TaskPlan.needsScreenshotGrounding(screen.elements)) {
            // Ground the prefetched frame with element numbers.
            val raw = runCatching {
                frameFuture.get(3, java.util.concurrent.TimeUnit.SECONDS)
            }.getOrNull()
            if (raw != null) groundedFromRaw(screen, raw)
            else groundedFrame(screen)
        } else {
            frameFuture.cancel(true); null
        }
        return screen to frame
    }

    private fun groundedFromRaw(screen: TaskPlan.ScreenState,
                                b64: String): String? {
        // Reuse the drawing path by feeding the prefetched frame
        // through the same overlay code as a fresh capture.
        return runCatching {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: return b64
            val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
            val scaleX = bmp.width.toFloat() /
                screenW.coerceAtLeast(1)
            val scaleY = bmp.height.toFloat() /
                screenH.coerceAtLeast(1)
            val canvas = Canvas(bmp)
            val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(255, 193, 7); style = Paint.Style.FILL }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK; textSize = 26f; isFakeBoldText = true }
            for (el in Speed.compactElements(screen.elements, 40)) {
                val x = el.centerX * scaleX; val y = el.centerY * scaleY
                canvas.drawCircle(x, y, 20f, circle)
                canvas.drawText(el.index.toString(), x - 8f, y + 9f,
                    textPaint)
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 55, out)
            bmp.recycle(); src.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrDefault(b64)
    }

    private fun runTask(context: Context, goalText: String) {
        val startedAt = taskStartedAt.takeIf { it > 0 }
            ?: System.currentTimeMillis()
        var replans = 0
        var modelVerifies = 0
        var completedTitles = mutableListOf<String>()
        val appHints = mutableListOf<String>()
        var cacheKeys = listOf<String>()
        var usedCache = false
        try {
            // 1) Local fast-path: simple 1-2 step goals need no
            //    planner call and no initial observation.
            val fast = Speed.fastPathPlan(goalText)
            var screen: TaskPlan.ScreenState
            var currentPlan: TaskPlan.Plan
            var freshScreen: TaskPlan.ScreenState? = null
            if (fast != null) {
                timing.fastPath = true
                timing.planMs = System.currentTimeMillis() - startedAt
                currentPlan = fast
                screen = TaskPlan.ScreenState("", emptyList(), emptyList())
                addLog("Fast path (no planner call): " +
                    "${fast.steps.size} step(s)")
            } else {
                val planStart = System.currentTimeMillis()
                val (observed, frame) = observeWithFrame()
                screen = observed ?: throw IllegalStateException(
                    "Could not read the screen. Is accessibility on?")
                freshScreen = screen
                // 2) Plan cache (goal+foreground app, or skill),
                //    revalidated against the live screen.
                val goalKey = Speed.cacheKey(goalText, screen.packageName)
                cacheKeys = listOfNotNull(goalKey,
                    currentSkillKey.ifEmpty { null })
                val cached = cacheKeys.firstNotNullOfOrNull {
                    planCache.get(it) }
                if (cached != null &&
                    Speed.firstStepRevalidates(cached, screen)) {
                    timing.cacheHit = true
                    usedCache = true
                    currentPlan = cached
                    addLog("Plan cache hit (no planner call)")
                } else {
                    if (cached != null) {
                        cacheKeys.forEach { planCache.invalidate(it) }
                        addLog("Cached plan no longer fits this " +
                            "screen; replanning")
                    }
                    if (!GeminiKeyStore.hasKey(context)) {
                        throw IllegalStateException(
                            "Add your free Gemini API key in setup first.")
                    }
                    // 3) Happy path: exactly one planner call.
                    currentPlan = plan(context, goalText, screen, "",
                        frame)
                }
                timing.planMs = System.currentTimeMillis() - planStart
            }
            addLog("Plan: " + currentPlan.summary.ifEmpty {
                "${currentPlan.steps.size} steps" } +
                " (${timing.planMs}ms)")
            phase = Phase.RUNNING; notifyChanged()
            var index = 0
            while (index < currentPlan.steps.size) {
                if (cancelled.get()) return finishCancelled(context)
                if (System.currentTimeMillis() - startedAt > TaskPlan.MAX_TASK_MS)
                    return finishFailed(context,
                        "Task timed out after 5 minutes. Done so far: " +
                            completedTitles.joinToString(", "))
                val step = currentPlan.steps[index]
                stepIndex = index + 1
                stepTotal = currentPlan.steps.size
                currentStep = step.title
                notifyChanged()
                addLog("Step ${index + 1}/${currentPlan.steps.size}: ${step.title}")
                speak(context,
                    "Step ${index + 1} of ${currentPlan.steps.size}: ${step.title}",
                    "Step ${index + 1} of ${currentPlan.steps.size}: ${step.title}",
                    "Step ${index + 1} of ${currentPlan.steps.size}: ${step.title}")

                if (step.risky && !awaitConfirmation(context, step)) {
                    if (cancelled.get()) return finishCancelled(context)
                    return finishFailed(context,
                        "Stopped before a risky step you did not confirm: " +
                            step.title)
                }

                var retries = 0
                var stepDone = false
                while (!stepDone) {
                    if (cancelled.get()) return finishCancelled(context)
                    val stepStart = System.currentTimeMillis()
                    // Reuse the planning observation for step 1
                    // instead of walking the tree twice.
                    val before = if (index == 0 && retries == 0 &&
                        freshScreen != null) freshScreen!!
                        else observe() ?: screen
                    freshScreen = null
                    val command = mapDispatch(context, step, before)
                        ?: TaskPlan.dispatchFor(step, before.elements)
                            ?.also { cmd ->
                                val label = cmd.optString("element_label")
                                if (label.isNotEmpty() &&
                                    !cmd.has("element_index")) {
                                    TaskPlan.resolveElement(
                                        before.elements, null, label, "")
                                        ?.let { cmd.put("element_index",
                                            it.index) }
                                }
                            }
                    val result = if (command == null) {
                        JSONObject().put("ok", false).put("error",
                            "Target element not found or ambiguous on screen")
                    } else dispatch(command)
                    val after = awaitSettle(step, before,
                        result.optBoolean("ok"))
                    screen = after
                    var verdict = Speed.localVerdict(step,
                        TaskPlan.verify(step.expect, before, after,
                            result.optBoolean("ok")),
                        result.optBoolean("ok"))
                    if (Speed.needsModelVerify(step, verdict,
                            modelVerifies) && !cancelled.get()) {
                        modelVerifies++
                        val verifyStart = System.currentTimeMillis()
                        verdict = modelVerify(context, goalText, step,
                            after)
                        timing.verifyMs +=
                            System.currentTimeMillis() - verifyStart
                        timing.modelVerifyCalls = modelVerifies
                    }
                    when (verdict) {
                        TaskPlan.Verdict.PASS -> {
                            learnFromStep(context, step, before, command)
                            timing.recordStep(
                                System.currentTimeMillis() - stepStart)
                            addLog("Verified: ${step.title} " +
                                "(${System.currentTimeMillis() - stepStart}ms)")
                            completedTitles.add(step.title)
                            if (step.kind == "open_app") {
                                step.args.optString("app_name")
                                    .takeIf { it.isNotBlank() }
                                    ?.let { appHints.add(it) }
                            }
                            if (after.packageName.isNotEmpty())
                                appHints.add(after.packageName)
                            stepDone = true
                        }
                        else -> {
                            val why = result.optString("error")
                                .ifEmpty { "expected screen state not reached" }
                            addLog("Step failed ($why)")
                            when (TaskPlan.recovery(retries, replans,
                                cancelled.get(),
                                System.currentTimeMillis() - startedAt >
                                    TaskPlan.MAX_TASK_MS)) {
                                TaskPlan.Recovery.RETRY_STEP -> {
                                    retries++
                                    addLog("Retrying step once")
                                    // Short event-aware pause, cancel
                                    // stays responsive.
                                    Speed.awaitCondition(250, 50,
                                        { cancelled.get() },
                                        { false })
                                }
                                TaskPlan.Recovery.REPLAN -> {
                                    replans++
                                    if (usedCache) {
                                        cacheKeys.forEach {
                                            planCache.invalidate(it) }
                                        usedCache = false
                                        addLog("Cached plan failed; " +
                                            "cache invalidated")
                                    }
                                    addLog("Replanning remaining steps")
                                    val doneNote = "Already done: " +
                                        completedTitles.joinToString("; ") +
                                        ". Failed step: ${step.title} ($why). " +
                                        "Plan ONLY the remaining steps from " +
                                        "the current screen."
                                    val replanStart =
                                        System.currentTimeMillis()
                                    currentPlan = plan(context, goalText,
                                        after, doneNote)
                                    timing.planMs +=
                                        System.currentTimeMillis() -
                                            replanStart
                                    index = -1 // restart loop on new plan
                                    stepDone = true
                                }
                                TaskPlan.Recovery.ASK_USER -> {
                                    if (usedCache) cacheKeys.forEach {
                                        planCache.invalidate(it) }
                                    return finishFailed(context,
                                        "I could not finish \"${step.title}\". " +
                                            "Done so far: " +
                                            completedTitles.joinToString(", ") +
                                            ". Tell me how to continue, or " +
                                            "try again.")
                                }
                                TaskPlan.Recovery.STOP ->
                                    return finishCancelled(context)
                            }
                        }
                    }
                }
                index++
            }
            phase = Phase.DONE
            lastSummary = "Done: $goalText"
            // Only fully successful plans enter the cache.
            if (!timing.fastPath && replans == 0 && cacheKeys.isNotEmpty()) {
                cacheKeys.forEach { planCache.put(it, currentPlan) }
            }
            addLog("Task complete")
            addLog(timing.summary(
                System.currentTimeMillis() - startedAt))
            Store.saveTaskTrace(context, goalText, completedTitles, true,
                appHints)
            speak(context, "Done. $goalText",
                "Ho gaya. $goalText", "Ho gaile. $goalText")
            notifyChanged()
        } catch (e: Exception) {
            if (cancelled.get()) return finishCancelled(context)
            finishFailed(context, e.message ?: "Task failed")
        }
    }


    private fun modelVerify(context: Context, goalText: String,
                            step: TaskPlan.Step,
                            screen: TaskPlan.ScreenState): TaskPlan.Verdict {
        return runCatching {
            val image = groundedFrame(screen, maxWidth = 480, quality = 50)
            val raw = plannerCall(context,
                TaskPlan.verifyPrompt(goalText, step.title, screen), image)
            when (TaskPlan.verifyVerdict(raw)) {
                true -> TaskPlan.Verdict.PASS
                false -> TaskPlan.Verdict.FAIL
                null -> TaskPlan.Verdict.FAIL
            }
        }.getOrElse {
            addLog("Model verify unavailable: ${it.message}")
            TaskPlan.Verdict.FAIL
        }
    }

    /** Pause for explicit confirmation. Voice yes/no or UI buttons.
     *  Times out after 90s as a decline. */
    private fun awaitConfirmation(context: Context,
                                  step: TaskPlan.Step): Boolean {
        phase = Phase.AWAITING_CONFIRM
        confirmPrompt = step.confirmText.ifEmpty { step.title }
        confirmGiven.set(false); confirmAnswer.set(false)
        addLog("Waiting for confirmation: $confirmPrompt")
        speak(context,
            "Before I do this, please confirm: $confirmPrompt. Say yes or no.",
            "Ye karne se pehle confirm karo: $confirmPrompt. Haan ya nahi bolo.",
            "Ii kare se pahile confirm kari: $confirmPrompt. Haan ya na boli.")
        notifyChanged()
        val deadline = System.currentTimeMillis() + 90_000
        while (!confirmGiven.get() &&
            System.currentTimeMillis() < deadline && !cancelled.get()) {
            Thread.sleep(50)
        }
        val approved = confirmGiven.get() && confirmAnswer.get() &&
            !cancelled.get()
        confirmPrompt = ""
        if (phase == Phase.AWAITING_CONFIRM) phase = Phase.RUNNING
        notifyChanged()
        return approved
    }

    private fun finishCancelled(context: Context) {
        phase = Phase.CANCELLED
        lastSummary = "Cancelled: $goal"
        addLog("Task cancelled")
        addLog(timing.summary(if (taskStartedAt > 0)
            System.currentTimeMillis() - taskStartedAt else 0))
        speak(context, "Okay, task cancelled.",
            "Theek hai, task band kar diya.",
            "Thik ba, task band kar deli.")
        notifyChanged()
    }

    private fun finishFailed(context: Context, message: String) {
        phase = Phase.FAILED
        lastSummary = message
        addLog("Task stopped: $message")
        addLog(timing.summary(if (taskStartedAt > 0)
            System.currentTimeMillis() - taskStartedAt else 0))
        Store.saveTaskTrace(context, goal, emptyList(), false)
        speak(context, message, message, message)
        notifyChanged()
    }
}

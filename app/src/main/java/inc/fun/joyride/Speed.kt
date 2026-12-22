package inc.`fun`.joyride

import org.json.JSONObject
import java.util.Locale

/**
 * Speed pass (v0.10.1-public / v0.9.1-claude): pure latency logic.
 * Plan cache, local fast-path, event-driven wait decisions, verify
 * gating and timing aggregation. No Android APIs — unit-tested.
 * Safety is unchanged: cached/fast plans go through the same risky
 * confirmation, window guards, bounded retry/replan and cancel.
 */
internal object Speed {

    // ---------- screen-change events (accessibility -> waiter) ----------

    /** Monotonic screen-event counter. The accessibility service bumps
     *  it on window/content events; settle waits wake on it instead of
     *  sleeping a fixed 650ms, with a short poll as fallback. */
    object ScreenEvents {
        private val lock = Object()
        @Volatile private var generation = 0L
        fun generation(): Long = generation
        fun notifyChanged() {
            synchronized(lock) { generation++; lock.notifyAll() }
        }
        /** Wait until the generation moves past [since] or [timeoutMs]
         *  elapses. Returns true if an event arrived. */
        fun awaitChange(since: Long, timeoutMs: Long): Boolean {
            if (timeoutMs <= 0) return generation != since
            val deadline = System.currentTimeMillis() + timeoutMs
            synchronized(lock) {
                while (generation == since) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) return false
                    try { lock.wait(left) }
                    catch (_: InterruptedException) { return generation != since }
                }
                return true
            }
        }
    }

    // ---------- generic cancellable wait (testable) ----------

    enum class WaitOutcome { READY, TIMEOUT, CANCELLED }

    /** Poll [condition] every [pollMs] until ready/timeout/cancel.
     *  Clock and sleep are injectable for tests. Cancel is checked
     *  before every sleep slice, so it stays responsive (< pollMs). */
    fun awaitCondition(
        timeoutMs: Long,
        pollMs: Long = 60,
        cancelled: () -> Boolean,
        condition: () -> Boolean,
        now: () -> Long = { System.currentTimeMillis() },
        sleep: (Long) -> Unit = { Thread.sleep(it) },
    ): WaitOutcome {
        val deadline = now() + timeoutMs.coerceAtLeast(0)
        while (true) {
            if (cancelled()) return WaitOutcome.CANCELLED
            if (condition()) return WaitOutcome.READY
            val left = deadline - now()
            if (left <= 0) return WaitOutcome.TIMEOUT
            sleep(minOf(pollMs.coerceAtLeast(1), left))
        }
    }

    /** How long a step may take to show its expected screen before it
     *  counts as failed. Happy path returns the moment the expectation
     *  is visible — these are ceilings, not sleeps. */
    fun settleTimeoutMs(kind: String, hasExpect: Boolean): Long = when {
        kind == "open_app" || kind == "open_settings" -> 3500
        kind == "search" -> 3000
        kind in setOf("tap_text", "tap_element", "long_press_text") ->
            if (hasExpect) 2000 else 800
        kind == "type_text" || kind == "press_enter" -> 1200
        kind == "wait" || kind == "wait_for" -> 400
        else -> if (hasExpect) 1800 else 700
    }

    /** Minimum settle before an unchanged screen may be judged, so a
     *  fast poll never reads the pre-action frame as the result. */
    fun minSettleMs(kind: String): Long = when (kind) {
        "open_app", "open_settings", "search" -> 250
        "wait", "wait_for" -> 0
        else -> 120
    }

    // ---------- verify gating: model only when truly inconclusive ----

    /** Kinds whose success is deterministic when dispatch said ok:
     *  no model call even if the visible tree looks unchanged
     *  (volume/brightness/qs already verify in dispatch). */
    private val deterministicKinds = setOf(
        "volume", "brightness", "qs_tile", "back", "home", "scroll",
        "swipe", "notifications", "quick_settings", "wait", "wait_for",
        "open_settings")

    /** Resolve a deterministic verdict without the model where safe.
     *  Returns PASS for deterministic kinds with ok dispatch and no
     *  unmet expectation; otherwise the verdict unchanged. */
    fun localVerdict(step: TaskPlan.Step, verdict: TaskPlan.Verdict,
                     actionOk: Boolean): TaskPlan.Verdict {
        if (verdict != TaskPlan.Verdict.INCONCLUSIVE) return verdict
        if (actionOk && step.kind in deterministicKinds &&
            step.expect.isEmpty()) return TaskPlan.Verdict.PASS
        return verdict
    }

    /** A model verify is worth its network round-trip only for a
     *  visual step (tap/type/open) with no expectation to check and
     *  no visible change, and only a bounded number of times. */
    fun needsModelVerify(step: TaskPlan.Step,
                         verdict: TaskPlan.Verdict,
                         modelVerifiesUsed: Int): Boolean =
        verdict == TaskPlan.Verdict.INCONCLUSIVE &&
            step.kind !in deterministicKinds &&
            modelVerifiesUsed < MAX_MODEL_VERIFIES

    const val MAX_MODEL_VERIFIES = 2

    // ---------- plan cache (goal + foreground app, and skills) -------

    fun normalizeGoal(raw: String): String =
        Logic.normalizeVoice(raw)
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    fun cacheKey(goal: String, foregroundPackage: String): String =
        normalizeGoal(goal) + "|" +
            foregroundPackage.lowercase(Locale.ROOT).trim()

    fun skillKey(skillName: String): String =
        "skill:" + normalizeGoal(skillName)

    /** Bounded in-memory plan cache. Plans are stored as JSON and
     *  re-parsed (hence re-validated, risky flags recomputed) on hit.
     *  Only fully successful plans are stored; a failed/replanned
     *  cached plan is invalidated by the engine. TTL keeps stale
     *  screens from being replayed forever. */
    class PlanCache(
        private val cap: Int = 24,
        private val ttlMs: Long = 30 * 60 * 1000L,
    ) {
        private data class Entry(val planJson: String, val at: Long)
        private val entries = LinkedHashMap<String, Entry>()

        @Synchronized
        fun get(key: String, now: Long = System.currentTimeMillis()):
                TaskPlan.Plan? {
            val e = entries[key] ?: return null
            if (now - e.at > ttlMs) { entries.remove(key); return null }
            // Refresh LRU order on hit.
            entries.remove(key); entries[key] = e
            return runCatching { TaskPlan.parsePlan(e.planJson) }
                .getOrElse { entries.remove(key); null }
        }

        @Synchronized
        fun put(key: String, plan: TaskPlan.Plan,
                now: Long = System.currentTimeMillis()) {
            if (key.isBlank() || plan.steps.isEmpty()) return
            // Never cache a plan that types secrets (parsePlan already
            // refuses those) or an oversized plan.
            if (plan.steps.size > TaskPlan.MAX_STEPS) return
            entries.remove(key)
            entries[key] = Entry(plan.toJson().toString(), now)
            while (entries.size > cap) {
                val eldest = entries.keys.firstOrNull() ?: break
                entries.remove(eldest)
            }
        }

        @Synchronized
        fun invalidate(key: String) { entries.remove(key) }

        @Synchronized
        fun clear() { entries.clear() }

        @Synchronized
        fun size(): Int = entries.size
    }

    /** Safe revalidation of a cached plan against the live screen:
     *  system/open-app first steps are screen-independent; a tap
     *  first step must still resolve its target, else replan. */
    fun firstStepRevalidates(plan: TaskPlan.Plan,
                             screen: TaskPlan.ScreenState): Boolean {
        val first = plan.steps.firstOrNull() ?: return false
        return when (first.kind) {
            "tap_text", "long_press_text" ->
                TaskPlan.resolveElement(screen.elements, null,
                    first.args.optString("text"), "") != null ||
                    screen.texts.any {
                        it.contains(first.args.optString("text"), true) }
            "tap_element" ->
                TaskPlan.resolveElement(screen.elements, null,
                    first.args.optString("label"),
                    first.args.optString("role")) != null
            else -> true
        }
    }

    // ---------- local fast-path: simple 1-2 step goals, no planner ---

    private val fastKinds = mapOf(
        "open_app" to "open_app", "volume" to "volume",
        "brightness" to "brightness", "qs_tile" to "qs_tile",
        "back" to "back", "home" to "home",
        "notifications" to "notifications",
        "quick_settings" to "quick_settings",
        "open_settings" to "open_settings", "search" to "search",
        "scroll" to "scroll", "click_text" to "tap_text")

    /** Package hint for common apps so open_app verifies
     *  deterministically instead of asking the model. */
    private val packageHints = mapOf(
        "whatsapp" to "whatsapp", "youtube" to "youtube",
        "instagram" to "instagram", "chrome" to "chrome",
        "settings" to "settings", "telegram" to "telegram",
        "gmail" to "gmail", "spotify" to "spotify",
        "facebook" to "facebook", "maps" to "maps",
        "camera" to "camera", "gallery" to "gallery",
        "clock" to "clock", "calculator" to "calculator")

    private fun stepFromCommand(command: JSONObject,
                                title: String): TaskPlan.Step? {
        val action = command.optString("action").lowercase(Locale.ROOT)
        val kind = fastKinds[action] ?: return null
        val args = JSONObject()
        for (key in listOf("app_name", "direction", "level", "tile",
            "state", "section", "query", "text", "steps", "via",
            "explicit_panel")) {
            if (command.has(key)) args.put(key, command.get(key))
        }
        if (kind == "tap_text") {
            args.put("text", command.optString("text"))
            if (args.optString("text").isBlank()) return null
        }
        val expect = if (kind == "open_app") {
            val hint = packageHints[args.optString("app_name")
                .lowercase(Locale.ROOT).trim()]
            if (hint != null) TaskPlan.Expect(packageContains = hint)
            else TaskPlan.Expect()
        } else TaskPlan.Expect()
        val risky = TaskPlan.isRisky(title, kind, args, false)
        if (risky) return null // risky never fast-paths
        return TaskPlan.Step(title.take(120), kind, args, expect,
            false, "")
    }

    private fun fastStepsFor(goal: String): List<TaskPlan.Step>? {
        val intent = Logic.parseVoice(goal)
        if (intent !is Logic.VoiceIntent.Command) return null
        val command = intent.command
        if (command.optString("action") == "sequence") {
            val arr = command.optJSONArray("commands") ?: return null
            if (arr.length() !in 1..2) return null
            val steps = (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { stepFromCommand(it, goal) } }
            return if (steps.size == arr.length()) steps else null
        }
        return stepFromCommand(command, goal)?.let { listOf(it) }
    }

    /** A goal the local parser already understands as 1-2 safe steps
     *  needs no planner call at all. Two halves joined by aur/and/
     *  phir each must parse locally; anything else returns null and
     *  the planner handles it. Send/delete/pay goals never qualify. */
    fun fastPathPlan(goal: String): TaskPlan.Plan? {
        val g = goal.trim()
        if (g.isEmpty() || Logic.containsSecret(g)) return null
        if (TaskPlan.isRisky(g, "", JSONObject(), false)) return null
        // Multi-clause goals the local parser only half-understands
        // must go to the planner, never silently drop a clause.
        val norm = normalizeGoal(g)
        if (listOf("jaake", "ja ke", "karke", "kar ke", "message",
                "photo", "video bhejo", "download", "ko bol", "ko bata")
                .any { norm.contains(it) }) return null
        // Whole-goal sequence (volume+brightness) is already 2 steps.
        (Logic.parseVoice(g) as? Logic.VoiceIntent.Command)?.let {
            if (it.command.optString("action") == "sequence") {
                return fastStepsFor(g)?.let { steps ->
                    TaskPlan.Plan("Fast path: $g", steps) }
            }
        }
        val parts = g.split(Regex(
            "(?i)\\s+(?:aur|and|phir|uske baad)\\s+"))
            .map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size == 2) {
            val a = fastStepsFor(parts[0]) ?: return null
            val b = fastStepsFor(parts[1]) ?: return null
            if (a.size + b.size > 2) return null
            return TaskPlan.Plan("Fast path: $g", a + b)
        }
        if (parts.size > 2) return null
        return fastStepsFor(g)?.let { TaskPlan.Plan("Fast path: $g", it) }
    }

    // ---------- compact planner payload ------------------------------

    /** Cap + prioritize the element index sent to the planner:
     *  interactive/labeled elements first, original order kept. */
    fun compactElements(elements: List<TaskPlan.Element>,
                        cap: Int = 48): List<TaskPlan.Element> {
        if (elements.size <= cap) return elements
        fun rank(el: TaskPlan.Element): Int = when {
            el.editable -> 0
            (el.clickable || el.checkable) &&
                (el.label.isNotBlank() || el.desc.isNotBlank()) -> 1
            el.clickable || el.checkable -> 2
            el.label.isNotBlank() -> 3
            else -> 4
        }
        return elements.withIndex()
            .sortedWith(compareBy({ rank(it.value) }, { it.index }))
            .take(cap).sortedBy { it.index }.map { it.value }
    }

    // ---------- timing instrumentation (no PII) ----------------------

    class Timing {
        var planMs: Long = 0
        var verifyMs: Long = 0
        var plannerCalls: Int = 0
        var modelVerifyCalls: Int = 0
        var cacheHit: Boolean = false
        var fastPath: Boolean = false
        private val stepMs = mutableListOf<Long>()
        fun recordStep(ms: Long) { stepMs.add(ms.coerceAtLeast(0)) }
        fun stepsMs(): List<Long> = stepMs.toList()
        fun summary(totalMs: Long): String =
            "Timing: plan=${planMs}ms steps=${stepMs}ms " +
                "verify=${verifyMs}ms total=${totalMs}ms " +
                "cache=${if (cacheHit) "hit" else "miss"} " +
                "fast=${if (fastPath) "yes" else "no"} " +
                "planner_calls=$plannerCalls " +
                "verify_calls=$modelVerifyCalls"
    }
}

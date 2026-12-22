package inc.`fun`.joyride

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Pure Phase-1 complex-task logic: plan schema/validation, element index,
 * deterministic verification, risky-step gating and recovery decisions.
 * No Android APIs — unit-tested on the JVM. The Android runtime lives in
 * TaskEngine; execution always goes through the existing dispatch tools.
 */
internal object TaskPlan {
    const val MAX_STEPS = 12
    const val MAX_TASK_MS = 5 * 60 * 1000L

    /** Planner models tried in order; 404/unsupported falls to the next. */
    val PLANNER_MODELS = listOf(
        "gemini-2.5-flash", "gemini-2.0-flash", "gemini-1.5-flash",
        "gemini-flash-latest")

    /** Step kinds the planner may emit. Anything else is rejected. */
    val STEP_KINDS = setOf(
        "open_app", "tap_text", "tap_element", "type_text", "press_enter",
        "scroll", "swipe", "back", "home", "wait", "wait_for",
        "volume", "brightness", "qs_tile", "open_settings", "search",
        "notifications", "quick_settings", "long_press_text")

    data class Expect(
        val packageContains: String = "",
        val textPresent: String = "",
        val textAbsent: String = "",
        val checkedLabel: String = "",
    ) {
        fun isEmpty() = packageContains.isEmpty() && textPresent.isEmpty() &&
            textAbsent.isEmpty() && checkedLabel.isEmpty()
        fun toJson() = JSONObject()
            .put("package_contains", packageContains)
            .put("text_present", textPresent)
            .put("text_absent", textAbsent)
            .put("checked_label", checkedLabel)
    }

    data class Step(
        val title: String,
        val kind: String,
        val args: JSONObject,
        val expect: Expect,
        val risky: Boolean,
        val confirmText: String,
    ) {
        fun toJson() = JSONObject()
            .put("title", title).put("kind", kind)
            .put("args", JSONObject(args.toString()))
            .put("expect", expect.toJson())
            .put("risky", risky).put("confirm_text", confirmText)
    }

    data class Plan(val summary: String, val steps: List<Step>) {
        fun toJson() = JSONObject().put("summary", summary)
            .put("steps", JSONArray().also { a -> steps.forEach { a.put(it.toJson()) } })
    }

    class PlanError(message: String) : Exception(message)

    private val riskyWords = listOf(
        "send", "bhej", "post", "share", "delete", "mita", "remove",
        "pay", "payment", "purchase", "buy", "order", "uninstall",
        "clear data", "erase", "transfer", "confirm order", "place order")

    /** A step is risky if the model flagged it or its text/action implies
     *  sending, posting, deleting, paying or another irreversible act. */
    fun isRisky(title: String, kind: String, args: JSONObject,
                modelFlag: Boolean): Boolean {
        if (modelFlag) return true
        val hay = (title + " " + kind + " " +
            args.optString("text") + " " + args.optString("label"))
            .lowercase(Locale.ROOT)
        return riskyWords.any { hay.contains(it) }
    }

    /** Extract the first JSON object from model text (fences tolerated). */
    fun extractJson(raw: String): JSONObject {
        val t = raw.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```").trim()
        val start = t.indexOf('{')
        val end = t.lastIndexOf('}')
        if (start < 0 || end <= start) throw PlanError("No JSON object in model reply")
        return runCatching { JSONObject(t.substring(start, end + 1)) }
            .getOrElse { throw PlanError("Model reply is not valid JSON") }
    }

    /** Strict plan validation. Unknown kinds, secret typing, oversized or
     *  empty plans are rejected — never executed raw. */
    fun parsePlan(raw: String): Plan {
        val root = extractJson(raw)
        val arr = root.optJSONArray("steps")
            ?: throw PlanError("Plan has no steps array")
        if (arr.length() == 0) throw PlanError("Plan has no steps")
        if (arr.length() > MAX_STEPS)
            throw PlanError("Plan exceeds $MAX_STEPS steps")
        val steps = mutableListOf<Step>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i)
                ?: throw PlanError("Step ${i + 1} is not an object")
            val kind = s.optString("kind").trim().lowercase(Locale.ROOT)
                .ifEmpty { s.optString("action").trim().lowercase(Locale.ROOT) }
            if (kind !in STEP_KINDS)
                throw PlanError("Step ${i + 1} kind not allowed: $kind")
            val args = s.optJSONObject("args") ?: JSONObject()
            // Flatten common model shapes: fields beside kind.
            for (key in listOf("app_name", "text", "label", "index", "role",
                "direction", "ms", "level", "tile", "state", "section",
                "query", "x1_ratio", "y1_ratio", "x2_ratio", "y2_ratio")) {
                if (!args.has(key) && s.has(key)) args.put(key, s.get(key))
            }
            validateArgs(i, kind, args)
            val title = s.optString("title").trim()
                .ifEmpty { kind.replace('_', ' ') }.take(120)
            val e = s.optJSONObject("expect") ?: JSONObject()
            val expect = Expect(
                packageContains = e.optString("package_contains").trim().take(80),
                textPresent = e.optString("text_present").trim().take(120),
                textAbsent = e.optString("text_absent").trim().take(120),
                checkedLabel = e.optString("checked_label").trim().take(120))
            val risky = isRisky(title, kind, args, s.optBoolean("risky", false))
            steps.add(Step(title, kind, args, expect, risky,
                s.optString("confirm_text").trim().take(200)
                    .ifEmpty { if (risky) title else "" }))
        }
        return Plan(root.optString("summary").trim().take(200), steps)
    }

    private fun validateArgs(i: Int, kind: String, args: JSONObject) {
        fun need(key: String) {
            val v = args.opt(key)
            if (v == null || (v is String && v.isBlank()))
                throw PlanError("Step ${i + 1} ($kind) needs $key")
        }
        when (kind) {
            "open_app" -> need("app_name")
            "tap_text", "long_press_text", "wait_for" -> need("text")
            "tap_element" -> {
                if (!args.has("index") && args.optString("label").isBlank())
                    throw PlanError("Step ${i + 1} (tap_element) needs index or label")
            }
            "type_text" -> {
                need("text")
                if (Logic.containsSecret(args.optString("text")))
                    throw PlanError("Step ${i + 1} would type a secret; refused")
            }
            "scroll" -> {
                val d = args.optString("direction", "down").lowercase(Locale.ROOT)
                if (d !in setOf("up", "down", "left", "right"))
                    throw PlanError("Step ${i + 1} bad scroll direction")
            }
            "qs_tile" -> need("tile")
            "open_settings" -> need("section")
            "search" -> need("query")
        }
    }

    // ---------- element index (two-eyes: tree side) ----------

    data class Element(
        val index: Int, val label: String, val role: String,
        val centerX: Int, val centerY: Int,
        val clickable: Boolean, val editable: Boolean,
        val checkable: Boolean, val checked: Boolean,
        val scrollable: Boolean, val enabled: Boolean,
        val viewId: String,
        val desc: String = "",
        val left: Int = 0, val top: Int = 0,
        val right: Int = 0, val bottom: Int = 0,
    ) {
        val width get() = (right - left).coerceAtLeast(0)
        val height get() = (bottom - top).coerceAtLeast(0)
        fun line(): String {
            val flags = mutableListOf<String>()
            if (clickable) flags.add("tap")
            if (editable) flags.add("edit")
            if (checkable) flags.add(if (checked) "on" else "off")
            if (scrollable) flags.add("scroll")
            if (!enabled) flags.add("disabled")
            val shown = label.ifEmpty { desc }.take(48)
            val extra = if (desc.isNotEmpty() && desc != label)
                " desc=\"${desc.take(32)}\"" else ""
            val id = viewId.substringAfterLast('/')
            return "[$index] ${flags.joinToString(" ")} \"$shown\"$extra" +
                (if (id.isNotEmpty()) " id=$id" else "") +
                " ($role) @$centerX,$centerY"
        }
    }

    fun roleOf(className: String, clickable: Boolean, editable: Boolean,
               checkable: Boolean): String {
        val c = className.lowercase(Locale.ROOT)
        return when {
            editable || c.contains("edittext") -> "text field"
            checkable || c.contains("switch") || c.contains("checkbox") -> "switch"
            c.contains("button") -> "button"
            c.contains("image") -> "image"
            c.contains("seekbar") || c.contains("slider") -> "slider"
            clickable -> "tappable"
            else -> "text"
        }
    }

    /** Build the numbered element index from ui_tree nodes. Password nodes
     *  and empty non-interactive nodes are excluded; duplicates by
     *  label+center collapse. */
    fun elementIndex(nodes: JSONArray, max: Int = 64): List<Element> {
        val out = mutableListOf<Element>()
        val seen = mutableSetOf<String>()
        for (i in 0 until nodes.length()) {
            if (out.size >= max) break
            val n = nodes.optJSONObject(i) ?: continue
            if (n.optBoolean("password")) continue
            val desc = n.optString("desc").trim()
            val label = n.optString("text").trim().ifEmpty { desc }
            val clickable = n.optBoolean("clickable")
            val editable = n.optBoolean("editable")
            val checkable = n.optBoolean("checkable")
            val scrollable = n.optBoolean("scrollable")
            if (label.isEmpty() && n.optString("view_id").isBlank() &&
                !clickable && !editable && !checkable) continue
            val b = n.optJSONObject("bounds") ?: continue
            val cx = b.optInt("center_x", -1); val cy = b.optInt("center_y", -1)
            if (cx < 0 || cy < 0) continue
            val key = label.lowercase(Locale.ROOT) + "|" +
                desc.lowercase(Locale.ROOT) + "@" + cx + "," + cy
            if (!seen.add(key)) continue
            out.add(Element(
                index = out.size, label = label.take(80),
                role = roleOf(n.optString("class"), clickable, editable, checkable),
                centerX = cx, centerY = cy, clickable = clickable,
                editable = editable, checkable = checkable,
                checked = n.optBoolean("checked"), scrollable = scrollable,
                enabled = n.optBoolean("enabled", true),
                viewId = n.optString("view_id"),
                desc = desc.take(80),
                left = b.optInt("left"), top = b.optInt("top"),
                right = b.optInt("right"), bottom = b.optInt("bottom")))
        }
        return out
    }

    /** Score an element against a planner label/role hint. Icon-only
     *  elements score through content description, view-id tokens and
     *  geometry (a sane tap target beats a full-screen container). */
    fun elementScore(el: Element, label: String, role: String): Int {
        if (!el.enabled) return -1
        val want = label.trim().lowercase(Locale.ROOT)
        fun textScore(haveRaw: String): Int {
            val have = haveRaw.lowercase(Locale.ROOT)
            if (want.isEmpty() || have.isEmpty()) return 0
            val base = when {
                have == want -> 100
                have.startsWith(want) ||
                    (want.startsWith(have) && have.isNotEmpty()) -> 70
                have.contains(want) -> 55
                want.contains(have) && have.length >= 3 -> 40
                else -> 0
            }
            if (base > 0) return base
            val wantTokens = want.split(Regex("[^a-z0-9]+"))
                .filter { it.length >= 3 }.toSet()
            val haveTokens = have.split(Regex("[^a-z0-9]+"))
                .filter { it.length >= 3 }.toSet()
            val overlap = wantTokens.intersect(haveTokens).size
            return if (overlap > 0)
                25 + 15 * overlap / maxOf(1, wantTokens.size) else 0
        }
        var score = maxOf(textScore(el.label), textScore(el.desc))
        // View-id tokens: "send_button"/"btnSend" match "send".
        val idTokens = el.viewId.substringAfterLast('/')
            .replace(Regex("([a-z])([A-Z])"), "$1 $2")
            .lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
        if (want.isNotEmpty() && idTokens.any {
                it == want || want.contains(it) }) {
            score = maxOf(score, 65)
        }
        if (score == 0) return 0
        if (role.isNotBlank() && el.role.equals(role, true)) score += 15
        if (el.clickable || el.editable || el.checkable) score += 5
        // Geometry: prefer real tap targets over huge containers/slivers.
        if (el.width in 40..900 && el.height in 40..500) score += 5
        if (el.width > 1400 || el.height > 1400) score -= 15
        if (el.width in 1..24 || el.height in 1..24) score -= 10
        return score
    }

    /** Sparse-tree grounding: screenshot numbers help when the tree has
     *  few elements, few labels, or several unlabeled tap targets. */
    fun needsScreenshotGrounding(elements: List<Element>): Boolean {
        if (elements.size < 8) return true
        val labeled = elements.count {
            it.label.isNotBlank() || it.desc.isNotBlank() }
        if (labeled * 5 < elements.size * 2) return true
        return elements.count {
            (it.clickable || it.checkable) && it.label.isBlank() &&
                it.desc.isBlank() } >= 3
    }

    /** Resolve a tap_element step against a FRESH index. Exact index wins
     *  only when its label still matches the hint (stale-index guard);
     *  otherwise best label score, requiring a clear winner. */
    fun resolveElement(elements: List<Element>, index: Int?,
                       label: String, role: String): Element? {
        if (index != null && index in elements.indices) {
            val el = elements[index]
            if (label.isBlank() ||
                elementScore(el, label, role) >= 40) return el
        }
        if (label.isBlank()) return null
        val scored = elements.map { it to elementScore(it, label, role) }
            .filter { it.second >= 40 }.sortedByDescending { it.second }
        if (scored.isEmpty()) return null
        if (scored.size > 1 && scored[0].second - scored[1].second < 10 &&
            scored[0].first.label.equals(scored[1].first.label, true))
            return null // genuinely ambiguous: caller replans/asks
        return scored[0].first
    }

    // ---------- deterministic verification ----------

    enum class Verdict { PASS, FAIL, INCONCLUSIVE }

    data class ScreenState(
        val packageName: String,
        val texts: List<String>,
        val elements: List<Element>,
    )

    fun screenState(packageName: String, nodes: JSONArray): ScreenState {
        val texts = mutableListOf<String>()
        for (i in 0 until nodes.length()) {
            val n = nodes.optJSONObject(i) ?: continue
            if (n.optBoolean("password")) continue
            n.optString("text").trim().takeIf { it.isNotEmpty() }
                ?.let { texts.add(it) }
        }
        return ScreenState(packageName, texts, elementIndex(nodes))
    }

    /** Deterministic expect check. INCONCLUSIVE means: ask the model. */
    fun verify(expect: Expect, before: ScreenState?,
               after: ScreenState, actionOk: Boolean): Verdict {
        if (!actionOk) return Verdict.FAIL
        if (expect.isEmpty()) {
            // No expectation: pass if the screen visibly changed.
            if (before == null) return Verdict.INCONCLUSIVE
            val changed = before.packageName != after.packageName ||
                before.texts.toSet() != after.texts.toSet()
            return if (changed) Verdict.PASS else Verdict.INCONCLUSIVE
        }
        if (expect.packageContains.isNotEmpty() &&
            !after.packageName.contains(expect.packageContains, true))
            return Verdict.FAIL
        fun hasText(t: String) = after.texts.any {
            it.contains(t, true) } ||
            after.elements.any { it.label.contains(t, true) }
        if (expect.textPresent.isNotEmpty() && !hasText(expect.textPresent))
            return Verdict.FAIL
        if (expect.textAbsent.isNotEmpty() && hasText(expect.textAbsent))
            return Verdict.FAIL
        if (expect.checkedLabel.isNotEmpty()) {
            val el = after.elements.firstOrNull {
                it.label.contains(expect.checkedLabel, true) }
                ?: return Verdict.FAIL
            if (!el.checked) return Verdict.FAIL
        }
        return Verdict.PASS
    }

    // ---------- recovery state machine ----------

    enum class Recovery { RETRY_STEP, REPLAN, ASK_USER, STOP }

    /** Bounded recovery: one retry, one replan, then ask/stop. */
    fun recovery(retriesUsed: Int, replansUsed: Int,
                 cancelled: Boolean, timedOut: Boolean): Recovery = when {
        cancelled || timedOut -> Recovery.STOP
        retriesUsed < 1 -> Recovery.RETRY_STEP
        replansUsed < 1 -> Recovery.REPLAN
        else -> Recovery.ASK_USER
    }

    // ---------- complex-goal detection (local voice routing) ----------

    private val complexMarkers = listOf(
        "bhej do", "bhejo", "bhej de", "send ", "download karke",
        "download kar ke", "karke", "kar ke", "phir ", "uske baad",
        "settings me jaake", "settings mein jaake", "jaake", "ja ke",
        "on karo aur", "photo bhejo", "video bhejo", "message karo",
        "whatsapp par", "whatsapp pe", "ko bol do", "ko bata do",
        "search karke", "dhundh ke", "dhoondh ke", "laga do aur")

    /** Multi-verb / multi-app goals go to the engine; simple commands keep
     *  the instant local path. */
    fun isComplexGoal(raw: String): Boolean {
        val t = Logic.normalizeVoice(raw)
        if (t.length < 12) return false
        if (complexMarkers.any { t.contains(it) }) return true
        val verbs = listOf("kholo", "open", "bhejo", "send", "likho",
            "type", "search", "download", "chalao", "play", "lagao",
            "band", "on karo", "off karo", "dikhao", "show")
            .count { t.contains(it) }
        return verbs >= 2
    }

    fun isCancelPhrase(raw: String): Boolean {
        val t = Logic.normalizeVoice(raw)
        return t in setOf("ruk jao", "ruko", "stop", "cancel", "band karo",
            "task band karo", "ruk ja", "stop task", "cancel task") ||
            t.contains("task cancel") || t.contains("kaam band")
    }

    fun isRepeatPhrase(raw: String): Boolean {
        val t = Logic.normalizeVoice(raw)
        return t.contains("phir se wahi") || t.contains("wahi karo") ||
            t.contains("repeat last") || t.contains("dobara wahi") ||
            t.contains("again wahi")
    }

    /** Yes/no for confirmation. Null = not an answer. */
    fun confirmAnswer(raw: String): Boolean? {
        val t = Logic.normalizeVoice(raw).trim()
        return when {
            t in setOf("haan", "han", "ha", "yes", "ok", "okay", "kar do",
                "kardo", "bhej do", "confirm", "theek hai", "thik hai",
                "ji haan", "sure") -> true
            t in setOf("nahi", "nahin", "no", "mat karo", "cancel",
                "ruk jao", "band karo", "nope") -> false
            else -> null
        }
    }

    // ---------- planner prompts / response parsing ----------

    fun plannerPrompt(goal: String, screen: ScreenState,
                      correctionRules: List<String>,
                      remainingNote: String = "",
                      mapHints: List<String> = emptyList()): String {
        val elements = Speed.compactElements(screen.elements, 48)
            .joinToString("\n") { it.line() }
            .ifEmpty { "(no elements visible)" }
        val rules = correctionRules.take(6).joinToString("\n") { "- $it" }
        val known = mapHints.take(12).joinToString("\n") { "- $it" }
        return """
You plan phone tasks for an Android assistant. Reply with ONLY a JSON object, no markdown.
Goal (user language may be Hinglish/Hindi/English/Bhojpuri): "$goal"
Current app package: ${screen.packageName}
Visible elements (index, flags, label, role, tap center):
$elements
${if (remainingNote.isNotEmpty()) "Context: $remainingNote\n" else ""}${if (rules.isNotEmpty()) "Learned corrections (respect them):\n$rules\n" else ""}${if (known.isNotEmpty()) "Known elements in this app from past success (label @ relative position; still verify on the current screen):\n$known\n" else ""}
Return: {"summary":"short plan","steps":[{"title":"...","kind":"...","args":{...},"expect":{"package_contains":"","text_present":"","text_absent":"","checked_label":""},"risky":false,"confirm_text":""}]}
Allowed kinds: open_app{app_name}, tap_text{text}, tap_element{index,label,role}, type_text{text}, press_enter, scroll{direction}, swipe{x1_ratio,y1_ratio,x2_ratio,y2_ratio}, back, home, wait{ms}, wait_for{text}, volume{direction,level}, brightness{direction,level}, qs_tile{tile,state}, open_settings{section}, search{query}, notifications, quick_settings, long_press_text{text}.
Rules: max $MAX_STEPS steps; prefer tap_text/tap_element with label over coordinates; element indices are only valid for the CURRENT screen, so for later screens use label hints; never type passwords/OTPs/PINs; mark risky=true for send/post/delete/pay/purchase steps and give confirm_text; every step needs a realistic expect (package or visible text after the step); shade-first for volume/brightness/wifi/bluetooth (qs_tile/volume/brightness, not Settings) unless goal explicitly needs Settings; if goal is impossible or ambiguous, return one step that opens the most relevant app and summary explaining the blocker.
""".trimIndent()
    }

    fun verifyPrompt(goal: String, stepTitle: String,
                     screen: ScreenState): String {
        val elements = Speed.compactElements(screen.elements, 32)
            .joinToString("\n") { it.line() }
            .ifEmpty { "(no elements visible)" }
        return """
Did this phone step succeed? Reply ONLY JSON: {"verdict":"pass"|"fail","reason":"short"}
Goal: "$goal"
Step just attempted: "$stepTitle"
Current app package: ${screen.packageName}
Visible elements:
$elements
Judge only from what is visible now.
""".trimIndent()
    }

    /** Parse a generateContent response into its text. */
    fun responseText(body: String): String {
        val root = runCatching { JSONObject(body) }
            .getOrElse { throw PlanError("Planner response is not JSON") }
        val candidates = root.optJSONArray("candidates")
            ?: throw PlanError("Planner returned no candidates")
        if (candidates.length() == 0) throw PlanError("Planner returned no candidates")
        val parts = candidates.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")
            ?: throw PlanError("Planner returned no content")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            sb.append(parts.optJSONObject(i)?.optString("text") ?: "")
        }
        if (sb.isBlank()) throw PlanError("Planner returned empty text")
        return sb.toString()
    }

    fun verifyVerdict(raw: String): Boolean? {
        val obj = runCatching { extractJson(raw) }.getOrNull() ?: return null
        return when (obj.optString("verdict").lowercase(Locale.ROOT)) {
            "pass", "success", "yes", "true" -> true
            "fail", "failure", "no", "false" -> false
            else -> null
        }
    }

    /** Build the dispatch command for a step. tap_element resolves against
     *  the fresh index; null means target not found/ambiguous. */
    fun dispatchFor(step: Step, elements: List<Element>): JSONObject? {
        val a = step.args
        fun cmd(action: String) = JSONObject().put("action", action)
        return when (step.kind) {
            "open_app" -> cmd("open_app").put("app_name", a.optString("app_name"))
            "tap_text" -> cmd("click_text").put("text", a.optString("text"))
            "long_press_text" -> {
                val el = resolveElement(elements, null,
                    a.optString("text"), "") ?: return null
                cmd("long_press").put("x", el.centerX).put("y", el.centerY)
            }
            "tap_element" -> {
                val el = resolveElement(elements,
                    if (a.has("index")) a.optInt("index") else null,
                    a.optString("label"), a.optString("role")) ?: return null
                cmd("tap").put("x", el.centerX).put("y", el.centerY)
                    .put("element_label", el.label)
            }
            "type_text" -> cmd("type_text").put("text", a.optString("text"))
            "press_enter" -> cmd("press_enter")
            "scroll" -> cmd("scroll")
                .put("direction", a.optString("direction", "down"))
            "swipe" -> cmd("swipe")
                .put("x1_ratio", a.optDouble("x1_ratio", 0.5))
                .put("y1_ratio", a.optDouble("y1_ratio", 0.8))
                .put("x2_ratio", a.optDouble("x2_ratio", 0.5))
                .put("y2_ratio", a.optDouble("y2_ratio", 0.3))
            "back" -> cmd("back")
            "home" -> cmd("home")
            "wait" -> cmd("wait").put("ms", a.optLong("ms", 800).coerceIn(0, 10000))
            "wait_for" -> cmd("wait_for").put("text", a.optString("text"))
            "volume" -> cmd("volume").apply {
                if (a.has("direction")) put("direction", a.optString("direction"))
                if (a.has("level")) put("level", a.optInt("level"))
                if (a.has("steps")) put("steps", a.optInt("steps"))
                if (a.has("via")) put("via", a.optString("via"))
                if (a.has("explicit_panel"))
                    put("explicit_panel", a.optBoolean("explicit_panel"))
            }
            "brightness" -> cmd("brightness").apply {
                if (a.has("direction")) put("direction", a.optString("direction"))
                if (a.has("level")) put("level", a.optInt("level"))
                if (a.has("amount")) put("amount", a.optString("amount"))
                if (a.has("via")) put("via", a.optString("via"))
                if (a.has("explicit_panel"))
                    put("explicit_panel", a.optBoolean("explicit_panel"))
            }
            "qs_tile" -> cmd("qs_tile").put("tile", a.optString("tile"))
                .put("state", a.optString("state", "toggle"))
            "open_settings" -> cmd("open_settings")
                .put("section", a.optString("section"))
            "search" -> cmd("search").put("query", a.optString("query"))
            "notifications" -> cmd("notifications")
            "quick_settings" -> cmd("quick_settings")
            else -> null
        }
    }
}

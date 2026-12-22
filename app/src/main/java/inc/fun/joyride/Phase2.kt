package inc.`fun`.joyride

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Phase-2 pure logic: named skills, on-device app maps, scheduled-task
 * parsing/recurrence, adaptive Live Screen frame policy and push-to-talk
 * state. No Android APIs — unit-tested on the JVM. Android persistence,
 * alarms and receivers live in Phase2Android; execution always goes
 * through TaskEngine (risky steps still confirm, never auto-send).
 */
internal object Phase2 {

    /** Extra Devanagari words Logic.normalizeVoice does not cover yet. */
    fun normalize(raw: String?): String {
        var t = (raw ?: "").lowercase(Locale.ROOT)
        val devDigits = "०१२३४५६७८९"
        t = t.map { c -> val i = devDigits.indexOf(c)
            if (i >= 0) '0' + i else c }.joinToString("")
        for ((from, to) in listOf(
            "नाम से" to "naam se", "नाम" to "naam", "सेव" to "save",
            "स्किल" to "skill", "हर रात" to "har raat",
            "हर सुबह" to "har subah", "हर दिन" to "har din",
            "रोज़" to "roz", "रोज" to "roz", "रात" to "raat",
            "सुबह" to "subah", "शाम" to "shaam", "कल" to "kal",
            "आज" to "aaj", "बजे" to "baje", "शुरू" to "shuru",
            "इसको" to "isko", "इसे" to "ise")) t = t.replace(from, to)
        return Logic.normalizeVoice(t)
            .replace(Regex("[\"'“”‘’]"), " ")
            .replace(Regex("\\s+"), " ").trim()
    }

    // ---------- skills ----------

    data class Skill(
        val name: String, val goal: String,
        val stepTitles: List<String>, val appHints: List<String>,
        val createdAt: Long, val runCount: Int = 0,
        val lastRunAt: Long = 0,
    ) {
        fun toJson() = JSONObject().put("name", name).put("goal", goal)
            .put("steps", JSONArray(stepTitles))
            .put("apps", JSONArray(appHints))
            .put("created_at", createdAt).put("run_count", runCount)
            .put("last_run_at", lastRunAt)
        /** Re-plan hint: previous step titles/apps, never coordinates. */
        fun plannerHint() = "Saved skill \"$name\". It worked before with " +
            "these steps: " + stepTitles.joinToString("; ") +
            (if (appHints.isNotEmpty())
                ". Apps used: " + appHints.joinToString(", ") else "") +
            ". Re-plan from the CURRENT screen; screens may have changed."
        companion object {
            fun fromJson(o: JSONObject): Skill? {
                val name = o.optString("name").trim()
                val goal = o.optString("goal").trim()
                if (name.isEmpty() || goal.isEmpty()) return null
                fun list(key: String): List<String> {
                    val a = o.optJSONArray(key) ?: return emptyList()
                    return (0 until a.length()).map { a.optString(it) }
                        .filter { it.isNotBlank() }
                }
                return Skill(name, goal, list("steps"), list("apps"),
                    o.optLong("created_at"), o.optInt("run_count"),
                    o.optLong("last_run_at"))
            }
        }
    }

    fun cleanSkillName(raw: String): String? {
        var n = normalize(raw)
            .removePrefix("skill ").removeSuffix(" skill")
            .removePrefix("the ").trim()
            .trim('.', ',', '!', '?', ':', ';', '-')
        n = n.replace(Regex("\\s+"), " ").trim()
        if (n.length !in 2..40) return null
        if (Logic.containsSecret(n)) return null
        if (n in setOf("save", "karo", "chalao", "run", "task", "isko",
                "ise", "this", "it")) return null
        if (n.split(" ").size > 5) return null
        return n
    }

    /** "isko morning routine naam se save karo" / "save this as X". */
    fun parseSkillSave(raw: String): String? {
        val t = normalize(raw)
        if (!t.contains("save")) return null
        val patterns = listOf(
            Regex("""(?:isko|ise|is task ko|is kaam ko|this task|this|it)?\s*(.+?)\s+naam se save(?: karo| kar do| karna| kar)?$"""),
            Regex("""save (?:this task|this|it|task)? ?as (.+)$"""),
            Regex("""save karo (.+?) naam se$"""),
            Regex("""(.+?) naam se save(?: karo| kar do| karna| kar)?$"""))
        for (p in patterns) {
            val m = p.find(t) ?: continue
            cleanSkillName(m.groupValues[1])?.let { return it }
        }
        return null
    }

    private val runVerbs = listOf("chalao", "chala do", "chala", "run",
        "start karo", "start", "shuru karo", "shuru", "play karo", "play",
        "lagao", "kar do", "karo")

    /** Voice run by name; longest matching skill name wins. A run verb
     *  (or the word skill) is required so plain mentions do not fire. */
    fun matchSkillRun(raw: String, skills: List<Skill>): Skill? {
        val t = normalize(raw)
        if (parseSkillSave(raw) != null) return null
        val hasVerb = runVerbs.any { v ->
            Regex("""(^|\s)${Regex.escape(v)}($|\s)""").containsMatchIn(t) } ||
            t.contains("skill")
        if (!hasVerb) return null
        return skills.filter { s ->
            val n = normalize(s.name)
            n.isNotEmpty() && (t == n || t.contains(" $n ") ||
                t.startsWith("$n ") || t.endsWith(" $n"))
        }.maxByOrNull { it.name.length }
    }

    /** Insert/replace by normalized name, capped. */
    fun upsertSkill(skills: List<Skill>, skill: Skill,
                    cap: Int = 50): List<Skill> {
        val key = normalize(skill.name)
        val kept = skills.filter { normalize(it.name) != key }
        return (kept + skill).takeLast(cap)
    }

    // ---------- app maps (learned element locations) ----------

    data class MapEntry(
        val pkg: String, val label: String, val desc: String,
        val viewId: String, val role: String,
        val relLeft: Double, val relTop: Double,
        val relRight: Double, val relBottom: Double,
        val screenSig: String, val success: Int, val lastSeen: Long,
    ) {
        val key get() = pkg + "|" + normalize(label.ifEmpty { desc }) +
            "|" + viewId.substringAfterLast('/')
        val relCenterX get() = (relLeft + relRight) / 2
        val relCenterY get() = (relTop + relBottom) / 2
        fun toJson() = JSONObject().put("pkg", pkg).put("label", label)
            .put("desc", desc).put("view_id", viewId).put("role", role)
            .put("l", relLeft).put("t", relTop).put("r", relRight)
            .put("b", relBottom).put("sig", screenSig)
            .put("success", success).put("last_seen", lastSeen)
        companion object {
            fun fromJson(o: JSONObject): MapEntry? {
                val pkg = o.optString("pkg")
                if (pkg.isEmpty()) return null
                return MapEntry(pkg, o.optString("label"),
                    o.optString("desc"), o.optString("view_id"),
                    o.optString("role"), o.optDouble("l"), o.optDouble("t"),
                    o.optDouble("r"), o.optDouble("b"), o.optString("sig"),
                    o.optInt("success"), o.optLong("last_seen"))
            }
        }
    }

    const val MAP_CAP = 600

    /** Only short, structural labels are learned — never message bodies,
     *  typed text or secrets. Editable fields learn by desc/viewId only. */
    fun learnable(el: TaskPlan.Element): Boolean {
        if (!el.clickable && !el.checkable && !el.editable) return false
        val label = if (el.editable) el.desc else el.label
        if (label.isBlank() && el.viewId.isBlank()) return false
        if (label.length > 40 || label.split(" ").size > 4) return false
        if (Logic.containsSecret(label + " " + el.desc)) return false
        if (Regex("""\d{6,}""").containsMatchIn(label)) return false
        return true
    }

    /** Structural screen signature: package + interactive labels only. */
    fun screenSignature(pkg: String,
                        elements: List<TaskPlan.Element>): String {
        val labels = elements
            .filter { it.clickable || it.checkable || it.editable }
            .map { normalize(it.label.ifEmpty { it.desc }) }
            .filter { it.isNotEmpty() && it.length <= 40 }
            .sorted().distinct().take(40)
        var h = 1469598103934665603L
        for (c in (pkg + "|" + labels.joinToString("|")))
            h = (h xor c.code.toLong()) * 1099511628211L
        return java.lang.Long.toHexString(h)
    }

    fun entryFrom(pkg: String, el: TaskPlan.Element, screenW: Int,
                  screenH: Int, sig: String, now: Long): MapEntry? {
        if (pkg.isEmpty() || screenW <= 0 || screenH <= 0) return null
        if (!learnable(el)) return null
        val l = if (el.left in 0 until screenW) el.left else el.centerX
        val r = if (el.right in 1..screenW && el.right > l) el.right
            else el.centerX
        val t = if (el.top in 0 until screenH) el.top else el.centerY
        val b = if (el.bottom in 1..screenH && el.bottom > t) el.bottom
            else el.centerY
        return MapEntry(pkg,
            if (el.editable) "" else el.label.take(40),
            el.desc.take(40), el.viewId.take(80), el.role,
            l.toDouble() / screenW, t.toDouble() / screenH,
            r.toDouble() / screenW, b.toDouble() / screenH,
            sig, 1, now)
    }

    /** Merge a fresh success; LRU-evict oldest beyond the cap. */
    fun upsertMap(entries: List<MapEntry>, entry: MapEntry,
                  cap: Int = MAP_CAP): List<MapEntry> {
        val old = entries.firstOrNull { it.key == entry.key }
        val merged = if (old == null) entry else entry.copy(
            success = old.success + 1)
        val kept = entries.filter { it.key != entry.key } + merged
        return kept.sortedBy { it.lastSeen }.takeLast(cap)
    }

    fun invalidateMap(entries: List<MapEntry>, key: String): List<MapEntry> =
        entries.filter { it.key != key }

    fun lookupMap(entries: List<MapEntry>, pkg: String, label: String,
                  sig: String = ""): MapEntry? {
        val want = normalize(label)
        if (want.isEmpty()) return null
        return entries.filter { it.pkg == pkg &&
                (normalize(it.label) == want || normalize(it.desc) == want ||
                    normalize(it.label).contains(want) ||
                    want.contains(normalize(it.label)) &&
                        it.label.length >= 3) }
            .sortedWith(compareByDescending<MapEntry> {
                if (sig.isNotEmpty() && it.screenSig == sig) 1 else 0 }
                .thenByDescending { it.success }
                .thenByDescending { it.lastSeen })
            .firstOrNull()
    }

    /** Verify a learned entry against the FRESH element index before any
     *  tap: label/desc/viewId must still match and the element must sit
     *  near the learned relative position. Returns the fresh element
     *  (fresh coordinates are tapped, never stale ones). */
    fun verifyMapEntry(entry: MapEntry, elements: List<TaskPlan.Element>,
                       screenW: Int, screenH: Int): TaskPlan.Element? {
        if (screenW <= 0 || screenH <= 0) return null
        val wantLabel = normalize(entry.label)
        val wantDesc = normalize(entry.desc)
        val wantId = entry.viewId.substringAfterLast('/')
        return elements.filter { el ->
            el.enabled && (el.clickable || el.checkable || el.editable) &&
            ((wantLabel.isNotEmpty() &&
                (normalize(el.label) == wantLabel ||
                    normalize(el.desc) == wantLabel)) ||
             (wantDesc.isNotEmpty() && normalize(el.desc) == wantDesc) ||
             (wantId.isNotEmpty() &&
                el.viewId.substringAfterLast('/') == wantId))
        }.minByOrNull { el ->
            abs(el.centerX.toDouble() / screenW - entry.relCenterX) +
                abs(el.centerY.toDouble() / screenH - entry.relCenterY)
        }?.takeIf { el ->
            abs(el.centerX.toDouble() / screenW - entry.relCenterX) <= 0.15 &&
            abs(el.centerY.toDouble() / screenH - entry.relCenterY) <= 0.15
        }
    }

    // ---------- scheduled tasks ----------

    enum class Recurrence { ONCE, DAILY }

    data class ParsedSchedule(
        val goal: String, val hour: Int, val minute: Int,
        val recurrence: Recurrence,
        /** 0 = today/next, 1 = tomorrow, -1 = next occurrence. */
        val dayOffset: Int,
    )

    data class Schedule(
        val id: String, val goal: String, val hour: Int, val minute: Int,
        val recurrence: Recurrence, val nextFireAt: Long,
        val exact: Boolean = false, val createdAt: Long = 0,
    ) {
        fun toJson() = JSONObject().put("id", id).put("goal", goal)
            .put("hour", hour).put("minute", minute)
            .put("recurrence", recurrence.name)
            .put("next_fire_at", nextFireAt).put("exact", exact)
            .put("created_at", createdAt)
        fun label(): String {
            val h12 = when { hour == 0 -> 12; hour > 12 -> hour - 12
                else -> hour }
            val ampm = if (hour < 12) "AM" else "PM"
            val whenText = if (recurrence == Recurrence.DAILY) "Every day"
                else "Once"
            return "%s %d:%02d %s — %s".format(whenText, h12, minute,
                ampm, goal)
        }
        companion object {
            fun fromJson(o: JSONObject): Schedule? {
                val id = o.optString("id"); val goal = o.optString("goal")
                if (id.isEmpty() || goal.isEmpty()) return null
                return Schedule(id, goal, o.optInt("hour"),
                    o.optInt("minute"),
                    runCatching { Recurrence.valueOf(
                        o.optString("recurrence")) }
                        .getOrDefault(Recurrence.ONCE),
                    o.optLong("next_fire_at"), o.optBoolean("exact"),
                    o.optLong("created_at"))
            }
        }
    }

    private val wordNumbers = mapOf(
        "ek" to 1, "do" to 2, "teen" to 3, "char" to 4, "chaar" to 4,
        "paanch" to 5, "panch" to 5, "chhe" to 6, "chhah" to 6,
        "saat" to 7, "aath" to 8, "nau" to 9, "das" to 10,
        "gyarah" to 11, "barah" to 12, "one" to 1, "two" to 2,
        "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "eleven" to 11, "twelve" to 12)

    /**
     * Local schedule parser (Hinglish/Hindi/English). Needs an explicit
     * time marker (baje / am / pm / hh:mm) so ordinary commands with
     * numbers never become schedules.
     */
    fun parseSchedule(raw: String): ParsedSchedule? {
        var t = normalize(raw)
        // Word numbers only directly before baje/am/pm.
        for ((word, num) in wordNumbers) {
            t = t.replace(Regex("""\b$word\s+(baje|am|pm)\b"""),
                "$num $1")
        }
        val timeRe = Regex(
            """\b(\d{1,2})(?::(\d{2}))?\s*(am|pm|baje|bajke|o'?clock)?\b""")
        val m = timeRe.findAll(t).firstOrNull { match ->
            val marker = match.groupValues[3]
            marker.isNotEmpty() || match.groupValues[2].isNotEmpty()
        } ?: return null
        var hour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59) return null
        val marker = m.groupValues[3]
        val daily = listOf("har raat", "har subah", "har din", "har roz",
            "every night", "every morning", "every day", "every evening",
            "daily", "roz ").any { t.contains(it) } ||
            t.startsWith("roz ")
        val nightContext = listOf("raat", "shaam", "night", "evening",
            "dopahar", "afternoon").any { t.contains(it) }
        val morningContext = listOf("subah", "morning").any { t.contains(it) }
        hour = when {
            marker == "pm" -> if (hour in 1..11) hour + 12 else hour
            marker == "am" -> if (hour == 12) 0 else hour
            nightContext && hour in 1..11 -> hour + 12
            morningContext && hour == 12 -> 0
            else -> hour
        }
        if (hour !in 0..23) return null
        val dayOffset = when {
            daily -> -1
            Regex("""\b(kal|tomorrow)\b""").containsMatchIn(t) -> 1
            Regex("""\b(aaj|today)\b""").containsMatchIn(t) -> 0
            else -> -1
        }
        // Goal = utterance minus schedule phrases.
        var goal = t.removeRange(m.range)
        for (phrase in listOf("har raat", "har subah", "har din",
                "har roz", "every night", "every morning", "every day",
                "every evening", "daily", "kal", "tomorrow", "aaj",
                "today", "raat ko", "subah ko", "shaam ko", "schedule karo",
                "schedule kar do", "schedule", "reminder lagao",
                "yaad dilao")) {
            goal = goal.replace(Regex("""(^|\s)${Regex.escape(phrase)}($|\s)"""), " ")
        }
        goal = goal.replace(Regex("\\s+"), " ").trim()
            .removePrefix("roz ").removePrefix("at ")
            .removePrefix("par ").removePrefix("pe ")
            .removeSuffix(" par").removeSuffix(" pe")
            .removeSuffix(" ko").trim()
            .trim('.', ',', '!', '?', '-')
        if (goal.length < 3) return null
        if (Logic.containsSecret(goal)) return null
        return ParsedSchedule(goal, hour, minute,
            if (daily) Recurrence.DAILY else Recurrence.ONCE, dayOffset)
    }

    /** Next fire time, or -1 for an explicit today-time already past. */
    fun nextFireAt(parsed: ParsedSchedule, nowMs: Long,
                   tz: TimeZone = TimeZone.getDefault()): Long {
        val cal = Calendar.getInstance(tz).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, parsed.hour)
            set(Calendar.MINUTE, parsed.minute)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        when {
            parsed.dayOffset == 1 -> cal.add(Calendar.DAY_OF_YEAR, 1)
            parsed.dayOffset == 0 -> {
                if (cal.timeInMillis <= nowMs) return -1
            }
            else -> if (cal.timeInMillis <= nowMs)
                cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    /** Advance a daily schedule past [nowMs]; -1 when not daily. */
    fun advanceDaily(schedule: Schedule, nowMs: Long,
                     tz: TimeZone = TimeZone.getDefault()): Long {
        if (schedule.recurrence != Recurrence.DAILY) return -1
        return nextFireAt(ParsedSchedule(schedule.goal, schedule.hour,
            schedule.minute, Recurrence.DAILY, -1), nowMs, tz)
    }

    enum class MissedAction { FIRE_NOW, ADVANCE_DAILY, DROP_MISSED, KEEP }

    /** Missed-task policy: small lateness fires, daily advances, a stale
     *  one-off is dropped (never runs hours late, never auto-sends). */
    fun missedAction(schedule: Schedule, nowMs: Long,
                     graceMs: Long = 30 * 60 * 1000L): MissedAction = when {
        schedule.nextFireAt > nowMs -> MissedAction.KEEP
        nowMs - schedule.nextFireAt <= graceMs -> MissedAction.FIRE_NOW
        schedule.recurrence == Recurrence.DAILY ->
            MissedAction.ADVANCE_DAILY
        else -> MissedAction.DROP_MISSED
    }

    // ---------- adaptive Live Screen frame policy ----------

    object FramePolicy {
        /** Capture interval: fast while a task runs or the screen is
         *  changing, slow when idle and unchanged. */
        fun intervalMs(taskRunning: Boolean, msSinceChange: Long,
                       unchangedStreak: Int): Long = when {
            taskRunning && msSinceChange < 2_000 -> 120
            taskRunning -> 200
            msSinceChange < 1_500 -> 240
            unchangedStreak >= 8 || msSinceChange > 10_000 -> 1_500
            unchangedStreak >= 3 || msSinceChange > 4_000 -> 700
            else -> 350
        }

        /** Changed-frame only, with a heartbeat so a static screen still
         *  proves liveness and a missed change self-heals. */
        fun shouldEncode(nowMs: Long, lastEncodeAt: Long, changed: Boolean,
                         taskRunning: Boolean, msSinceChange: Long,
                         unchangedStreak: Int): Boolean {
            val since = nowMs - lastEncodeAt
            if (since < intervalMs(taskRunning, msSinceChange,
                    unchangedStreak)) return false
            if (changed) return true
            return since >= if (taskRunning) 1_000 else 2_500
        }
    }

    // ---------- push-to-talk (wake-word alternative) ----------

    enum class PttAction { START_LISTENING, STOP_LISTENING,
        START_SESSION_THEN_LISTEN, MUTED, NEED_PERMISSION }

    /**
     * Push-to-talk state logic. There is deliberately NO always-on wake
     * word: SpeechRecognizer is a bounded-session recognizer (beeps, mic
     * indicator, OEM background kills), so a restart loop would drain
     * battery, hold the mic open and still miss/false-fire. The tile,
     * widget, app shortcut and Mic button are the honest trigger;
     * listening is bounded and visibly indicated.
     */
    fun pushToTalkAction(hasMicPermission: Boolean, muted: Boolean,
                         sessionActive: Boolean,
                         listening: Boolean): PttAction = when {
        !hasMicPermission -> PttAction.NEED_PERMISSION
        muted -> PttAction.MUTED
        listening -> PttAction.STOP_LISTENING
        sessionActive -> PttAction.START_LISTENING
        else -> PttAction.START_SESSION_THEN_LISTEN
    }

    const val WAKE_WORD_NOTE =
        "No always-on wake word: keeping the microphone open all day " +
        "would drain battery, hurt privacy and still be unreliable on " +
        "this phone (Android speech recognition runs in short sessions, " +
        "not as a wake-word engine). Use push-to-talk instead: the Quick " +
        "Settings tile, the home-screen widget, the app shortcut, or the " +
        "Mic button. The mic is on only while you see Listening, and it " +
        "is off by default."
}

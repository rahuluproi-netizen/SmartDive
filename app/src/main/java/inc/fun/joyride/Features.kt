package inc.`fun`.joyride

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Reply language, auto-detected per message; manual override wins. */
internal enum class Lang { ENGLISH, HINGLISH, BHOJPURI }

internal object LanguageDetector {
    private val bhojpuriMarkers = listOf(
        "kaise ba", "ka haal ba", "tohara", "tohar", "hamra", "hamar",
        "raura", "bani", "baani", "kaha ba", "kahan ba", "ka karat",
        "karat bani", "khaile", "piyale", "jaiye", "aaiye", "boliye na",
        "kuchhu", "ekra", "okara", "jekara", "tekara", "mili ka",
        "hoi ka", "kari ka", "dekhi", "suni", "kari", "batawa", "bataai",
        "kauno", "kawan", "kahe", "kaise bani", "thik ba", "theek ba",
        "bahut badhiya ba", "chal jai", "ho jai", "kar di", "de di",
        "le li", "aa gaile", "gaile bani", "rahe ke", "khatir",
    )
    private val hinglishMarkers = listOf(
        "karo", "kar do", "kardo", "kholo", "khol do", "bhejo", "bhej do",
        "bolo", "batao", "kaise", "kya", "hai", "hain", "nahi", "nahin",
        "mujhe", "mera", "meri", "tum", "aap", "yeh", "ye ", "woh", "wo ",
        "abhi", "phir", "fir", "jaldi", "dhire", "dheere", "upar", "neeche",
        "peeche", "aage", "band", "chalu", "chalao", "dikhao", "sunao",
        "likho", "padho", "samjhao", "sikhao", "seekhna", "chahiye",
        "kitna", "kitni", "kab", "kahan", "kyun", "kyu", "accha", "theek",
        "thik hai", "haan", "hanji", "bhai", "yaar", "zara", "thoda",
        "wala", "wali", "mein", "aur", "lekin", "magar", "toh", "bhi",
        "galat", "sahi", "wahan", "yahan", "idhar", "udhar",
        "se baat", "baat karo", "kaam karo", "karna hai", "karna h",
    )
    private val devanagariBhojpuri = listOf(
        "कइसे बा", "तोहरा", "हमरा", "रउरा", "बानी", "कहत बानी", "खातिर",
        "कवन", "काहे", "बतावा", "देखीं", "सुनीं", "ठीक बा", "हो जाई",
    )

    fun detect(raw: String?): Lang {
        val t = " " + (raw ?: "").lowercase(Locale.ROOT).trim() + " "
        if (t.isBlank()) return Lang.ENGLISH
        var bhojpuri = 0
        var hinglish = 0
        for (m in bhojpuriMarkers) if (t.contains(m)) bhojpuri += 2
        for (m in devanagariBhojpuri) if (t.contains(m)) bhojpuri += 3
        // Standalone "ba" at sentence end is a strong Bhojpuri signal.
        if (Regex("\\bba\\s*[.?!]?\\s*$").containsMatchIn(t.trim())) bhojpuri += 2
        for (m in hinglishMarkers) if (t.contains(m)) hinglish++
        val devanagari = t.any { it in '\u0900'..'\u097F' }
        if (devanagari && bhojpuri == 0) hinglish += 3
        return when {
            bhojpuri >= 2 && bhojpuri >= hinglish -> Lang.BHOJPURI
            hinglish >= 1 -> Lang.HINGLISH
            else -> Lang.ENGLISH
        }
    }

    /** Explicit override phrases; null when the message is not an override. */
    fun overrideFrom(raw: String?): Lang? {
        val t = (raw ?: "").lowercase(Locale.ROOT)
        val wants = listOf("me bolo", "mein bolo", "me baat", "mein baat",
            "speak in", "talk in", "reply in", "language")
        if (wants.none { t.contains(it) } && !t.contains("bhojpuri") &&
            !t.contains("hinglish")) return null
        return when {
            t.contains("bhojpuri") -> Lang.BHOJPURI
            t.contains("hinglish") || t.contains("hindi") -> Lang.HINGLISH
            t.contains("english") -> Lang.ENGLISH
            else -> null
        }
    }

    fun resolve(raw: String?, override: Lang?): Lang =
        override ?: detect(raw)

    fun reply(lang: Lang, english: String, hinglish: String,
              bhojpuri: String): String = when (lang) {
        Lang.ENGLISH -> english
        Lang.HINGLISH -> hinglish
        Lang.BHOJPURI -> bhojpuri
    }

    fun instruction(lang: Lang): String = when (lang) {
        Lang.ENGLISH -> "Reply in English."
        Lang.HINGLISH -> "Reply in natural Hinglish (Roman Hindi mixed with English)."
        Lang.BHOJPURI -> "Reply in natural Bhojpuri (Roman script)."
    }
}

/** Step-by-step teach templates for app features, in all three languages. */
internal object Teach {
    data class Guide(val topic: String, val steps: Map<Lang, List<String>>,
                     val screen: String)

    private fun guide(topic: String, screen: String,
                      en: List<String>, hi: List<String>,
                      bh: List<String>) =
        Guide(topic, mapOf(Lang.ENGLISH to en, Lang.HINGLISH to hi,
            Lang.BHOJPURI to bh), screen)

    val guides: List<Guide> = listOf(
        guide("gemini live", "home",
            listOf("Open Smart Dive.",
                "Paste your free Gemini API key in setup.",
                "Allow the permissions Smart Dive asks for.",
                "Tap Start Gemini Live and allow the microphone.",
                "Speak naturally; interrupt anytime to change the task."),
            listOf("Smart Dive kholo.",
                "Setup me apni free Gemini API key paste karo.",
                "Smart Dive jo permissions mange, wo allow karo.",
                "Start Gemini Live dabao aur mic allow karo.",
                "Seedha bolo; beech me tok kar kaam badal sakte ho."),
            listOf("Smart Dive kholi.",
                "Setup me apna free Gemini API key paste kari.",
                "Smart Dive je permissions mange, u allow kari.",
                "Start Gemini Live dabai aur mic allow kari.",
                "Seedha boli; beech me tok ke kaam badal sakat bani.")),
        guide("api key", "home",
            listOf("Go to aistudio.google.com/apikey and sign in.",
                "Tap Create API key and copy it.",
                "In Smart Dive setup, paste the key.",
                "Tap Continue. It stays encrypted on this phone."),
            listOf("aistudio.google.com/apikey par jao aur sign in karo.",
                "Create API key dabao aur key copy karo.",
                "Smart Dive setup me key paste karo.",
                "Continue dabao. Key phone me encrypted rehti hai."),
            listOf("aistudio.google.com/apikey par jai aur sign in kari.",
                "Create API key dabai aur key copy kari.",
                "Smart Dive setup me key paste kari.",
                "Continue dabai. Key phone me encrypted rahela.")),
        guide("live screen", "home",
            listOf("Start a session first.",
                "Tap Live screen in Settings.",
                "Accept Android's screen-share consent.",
                "Frames go to Google with your key only while Live Screen is on.",
                "Turn it off anytime from the same row."),
            listOf("Pehle session start karo.",
                "Settings me Live screen dabao.",
                "Android ki screen-share permission accept karo.",
                "Frames tabhi Google ko jate hain jab Live Screen on ho, tumhari key ke saath.",
                "Usi row se kabhi bhi band kar sakte ho."),
            listOf("Pahile session start kari.",
                "Settings me Live screen dabai.",
                "Android ke screen-share permission accept kari.",
                "Frames tabbe Google ke jala jab Live Screen on ho, tohara key ke saath.",
                "Uhe row se kabhi bhi band kar sakat bani.")),
        guide("cursor", "home",
            listOf("Start a session; the white cursor appears on screen.",
                "It glides to the real target before every tap or type.",
                "Green ring means success, red means it failed, amber means blocked.",
                "Touching the screen yourself pauses the AI input."),
            listOf("Session start karo; safed cursor screen par aayega.",
                "Har tap ya type se pehle wo asli jagah par jata hai.",
                "Hara ring matlab ho gaya, laal matlab nahi hua, peela matlab blocked.",
                "Tum khud touch karo to AI ruk jata hai."),
            listOf("Session start kari; safed cursor screen par aai.",
                "Har tap ya type se pahile u asli jagah par jala.",
                "Hara ring matlab ho gaile, laal matlab nahi bhail, peela matlab blocked.",
                "Raua khud touch kari ta AI ruk jala.")),
        guide("session", "home",
            listOf("Tap Start on the home screen.",
                "A session runs up to 60 minutes.",
                "Stop anytime with Stop, the tile, or the notification.",
                "Locking the phone ends the session."),
            listOf("Home screen par Start dabao.",
                "Session 60 minute tak chalta hai.",
                "Stop, tile ya notification se kabhi bhi band karo.",
                "Phone lock karne par session band ho jata hai."),
            listOf("Home screen par Start dabai.",
                "Session 60 minute tak chalela.",
                "Stop, tile ya notification se kabhi bhi band kari.",
                "Phone lock kare par session band ho jala.")),
        guide("permissions", "permissions",
            listOf("Open Settings in Smart Dive and tap Re-run setup.",
                "Turn on Accessibility for Smart Dive Controls.",
                "Allow Display over other apps, Microphone and Notifications.",
                "Green check means that permission is on."),
            listOf("Smart Dive me Settings kholo aur Re-run setup dabao.",
                "Smart Dive Controls ke liye Accessibility on karo.",
                "Display over other apps, Microphone aur Notifications allow karo.",
                "Green check matlab wo permission on hai."),
            listOf("Smart Dive me Settings kholi aur Re-run setup dabai.",
                "Smart Dive Controls khatir Accessibility on kari.",
                "Display over other apps, Microphone aur Notifications allow kari.",
                "Green check matlab u permission on ba.")),
    )

    private val aliases = mapOf(
        "gemini" to "gemini live", "realtime" to "gemini live",
        "key" to "api key", "live screen" to "live screen",
        "screen share" to "live screen", "cursor" to "cursor",
        "mouse" to "cursor", "session" to "session",
        "permissions" to "permissions", "permission" to "permissions",
        "setup" to "permissions",
    )

    fun find(raw: String?): Guide? {
        val t = (raw ?: "").lowercase(Locale.ROOT)
        guides.firstOrNull { t.contains(it.topic) }?.let { return it }
        for ((alias, topic) in aliases) {
            if (t.contains(alias)) return guides.first { it.topic == topic }
        }
        return null
    }

    fun isTeachRequest(raw: String?): Boolean {
        val t = (raw ?: "").lowercase(Locale.ROOT)
        return listOf("sikhao", "sikha do", "seekhna", "teach me",
            "how to", "kaise karu", "kaise karun", "kaise hota",
            "samjhao", "guide karo", "step by step", "show me",
            "dikhao kaise", "batao kaise", "kaise ba", "kaise kari")
            .any { t.contains(it) }
    }

    fun render(guide: Guide, lang: Lang): String {
        val steps = guide.steps[lang] ?: guide.steps[Lang.HINGLISH]!!
        return steps.mapIndexed { i, s -> "${i + 1}. $s" }
            .joinToString("\n")
    }
}

/**
 * Self-learning core (pure): records intended vs actual, detects mismatch,
 * derives correction rules, and computes telemetry. Destructive actions
 * are logged only — never learned from, never auto-retried.
 */
internal object Learner {
    val destructiveMarkers = listOf(
        "send", "delete", "pay", "payment", "purchase", "buy", "install",
        "uninstall", "transfer", "bhejo", "bhej do", "mitao", "hatao",
    )

    fun isDestructive(action: String, target: String): Boolean {
        val hay = (action + " " + target).lowercase(Locale.ROOT)
        return destructiveMarkers.any { hay.contains(it) }
    }

    data class Record(
        val at: Long, val action: String, val intended: String,
        val actual: String, val app: String, val ok: Boolean,
        val wrong: Boolean, val latencyMs: Long, val errorType: String,
        val generation: Long,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("at", at).put("action", action).put("intended", intended)
            .put("actual", actual).put("app", app).put("ok", ok)
            .put("wrong", wrong).put("latency_ms", latencyMs)
            .put("error_type", errorType).put("generation", generation)

        companion object {
            fun fromJson(o: JSONObject) = Record(
                o.optLong("at"), o.optString("action"),
                o.optString("intended"), o.optString("actual"),
                o.optString("app"), o.optBoolean("ok"),
                o.optBoolean("wrong"), o.optLong("latency_ms"),
                o.optString("error_type"), o.optLong("generation"))
        }
    }

    data class Rule(
        val id: String, val app: String, val target: String,
        val preferredText: String, val dx: Int, val dy: Int,
        val enabled: Boolean, val createdAt: Long, val reason: String,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id).put("app", app).put("target", target)
            .put("preferred_text", preferredText).put("dx", dx).put("dy", dy)
            .put("enabled", enabled).put("created_at", createdAt)
            .put("reason", reason)

        companion object {
            fun fromJson(o: JSONObject) = Rule(
                o.optString("id"), o.optString("app"),
                o.optString("target"), o.optString("preferred_text"),
                o.optInt("dx"), o.optInt("dy"),
                o.optBoolean("enabled", true), o.optLong("created_at"),
                o.optString("reason"))
        }
    }

    /**
     * Mismatch: failed action, found text differs from the intended exact
     * target, or the app after the action is not the expected package.
     */
    fun isMismatch(action: String, intended: String, result: JSONObject,
                   expectedPackage: String, actualPackage: String): Boolean {
        if (!result.optBoolean("ok")) return true
        val found = result.optString("text", "")
        if ((action == "click_text" || action == "find_click") &&
            found.isNotEmpty() && intended.isNotEmpty() &&
            !found.equals(intended, ignoreCase = true) &&
            !found.contains(intended, ignoreCase = true)) return true
        if (expectedPackage.isNotEmpty() && actualPackage.isNotEmpty() &&
            expectedPackage != actualPackage) return true
        return false
    }

    fun isCorrectionPhrase(raw: String?): Boolean {
        val t = Logic.normalizeVoice(raw)
        return listOf("galat tap", "galat click", "wahan nahi", "waha nahi",
            "wrong tap", "wrong click", "galat jagah", "ye nahi tha",
            "that was wrong", "galat ho gaya")
            .any { t.contains(it) }
    }

    /** Rule derived from a user-confirmed correction; null if destructive. */
    fun ruleFromCorrection(id: String, record: Record,
                           preferredText: String, dx: Int, dy: Int,
                           now: Long): Rule? {
        if (isDestructive(record.action, record.intended)) return null
        return Rule(id, record.app, record.intended,
            preferredText.ifBlank { record.actual }, dx, dy,
            enabled = true, createdAt = now, reason = "user_correction")
    }

    fun findRule(rules: List<Rule>, app: String, target: String): Rule? =
        rules.firstOrNull {
            it.enabled && it.app == app &&
                it.target.equals(target, ignoreCase = true)
        }

    data class Stats(val total: Int, val success: Int, val wrong: Int,
                     val avgLatencyMs: Long,
                     val failuresByType: Map<String, Int>) {
        val successRate: Double
            get() = if (total == 0) 1.0 else success.toDouble() / total
        val wrongRate: Double
            get() = if (total == 0) 0.0 else wrong.toDouble() / total

        fun toJson(): JSONObject {
            val failures = JSONObject()
            for ((k, v) in failuresByType) failures.put(k, v)
            return JSONObject()
                .put("actions_total", total)
                .put("success_rate", successRate)
                .put("wrong_action_rate", wrongRate)
                .put("avg_latency_ms", avgLatencyMs)
                .put("failures_by_type", failures)
        }
    }

    fun stats(records: List<Record>): Stats {
        if (records.isEmpty()) return Stats(0, 0, 0, 0, emptyMap())
        val failures = mutableMapOf<String, Int>()
        for (r in records) {
            if (!r.ok) {
                val key = r.errorType.ifBlank { "unknown" }
                failures[key] = (failures[key] ?: 0) + 1
            }
        }
        return Stats(
            total = records.size,
            success = records.count { it.ok && !it.wrong },
            wrong = records.count { it.wrong },
            avgLatencyMs = records.sumOf { it.latencyMs } / records.size,
            failuresByType = failures,
        )
    }

    fun recordsJson(records: List<Record>): JSONArray {
        val arr = JSONArray()
        records.forEach { arr.put(it.toJson()) }
        return arr
    }

    fun rulesJson(rules: List<Rule>): JSONArray {
        val arr = JSONArray()
        rules.forEach { arr.put(it.toJson()) }
        return arr
    }
}

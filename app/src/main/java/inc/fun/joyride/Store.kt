package inc.`fun`.joyride

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * On-device context: session transcript, setup state, memory entries and
 * routines/macros. Secrets are never stored here (the Gemini API key lives
 * Keystore-encrypted in GeminiKeyStore). All data stays in private
 * SharedPreferences; backup is disabled app-wide.
 */
internal object Store {
    private const val PREFS = "smartdive_store"
    private const val MAX_TRANSCRIPT = 100
    private const val MAX_MEMORY = 500

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun today(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    // ---- voice / transcript ----
    fun setVoiceLast(context: Context, text: String) =
        prefs(context).edit().putString("voice_last", text).apply()

    fun voiceLast(context: Context): String =
        prefs(context).getString("voice_last", "") ?: ""

    fun appendTranscript(context: Context, who: String, text: String) {
        if (text.isBlank()) return
        val all = transcript(context)
        all.put(JSONObject().put("who", who).put("text", text.take(1000))
            .put("at", System.currentTimeMillis()))
        while (all.length() > MAX_TRANSCRIPT) all.remove(0)
        prefs(context).edit().putString("transcript", all.toString()).apply()
    }

    fun transcript(context: Context): JSONArray =
        runCatching { JSONArray(prefs(context).getString("transcript", "[]")) }
            .getOrDefault(JSONArray())

    fun clearTranscript(context: Context) =
        prefs(context).edit().remove("transcript").apply()

    // ---- first-run setup / Gemini Live settings ----
    fun setupDone(context: Context): Boolean =
        prefs(context).getBoolean("setup_done", false)

    fun setSetupDone(context: Context, done: Boolean) =
        prefs(context).edit().putBoolean("setup_done", done).apply()

    fun geminiModel(context: Context): String {
        val m = prefs(context).getString("gemini_model", null)
        return if (m in GeminiProtocol.MODELS) m!!
        else GeminiProtocol.DEFAULT_MODEL
    }

    fun setGeminiModel(context: Context, model: String) {
        if (model in GeminiProtocol.MODELS) {
            prefs(context).edit().putString("gemini_model", model).apply()
        }
    }

    /** Planner (generateContent) model that last worked for this key. */
    fun plannerModel(context: Context): String =
        prefs(context).getString("planner_model", null)
            ?.takeIf { it in TaskPlan.PLANNER_MODELS }
            ?: TaskPlan.PLANNER_MODELS.first()

    fun setPlannerModel(context: Context, model: String) {
        if (model in TaskPlan.PLANNER_MODELS) {
            prefs(context).edit().putString("planner_model", model).apply()
        }
    }

    // ---- complex-task traces (goal + step titles only; no screen text,
    // no typed content, no message bodies) ----
    fun saveTaskTrace(context: Context, goal: String,
                      stepTitles: List<String>, success: Boolean,
                      appHints: List<String> = emptyList()) {
        val all = taskTraces(context)
        all.put(JSONObject()
            .put("goal", goal.take(300))
            .put("steps", JSONArray(stepTitles.map { it.take(120) }))
            .put("apps", JSONArray(appHints.distinct()
                .map { it.take(60) }))
            .put("success", success)
            .put("at", System.currentTimeMillis()))
        while (all.length() > 30) all.remove(0)
        prefs(context).edit().putString("task_traces", all.toString()).apply()
    }

    fun taskTraces(context: Context): JSONArray =
        runCatching { JSONArray(prefs(context).getString("task_traces", "[]")) }
            .getOrDefault(JSONArray())

    fun lastTaskGoal(context: Context): String? {
        val all = taskTraces(context)
        for (i in all.length() - 1 downTo 0) {
            val t = all.optJSONObject(i) ?: continue
            if (t.optBoolean("success")) return t.optString("goal")
                .takeIf { it.isNotBlank() }
        }
        return null
    }

    // ---- memory ----
    private fun memoryEntries(context: Context): JSONArray =
        runCatching { JSONArray(prefs(context).getString("memory", "[]")) }
            .getOrDefault(JSONArray())

    private fun saveMemory(context: Context, entries: JSONArray) =
        prefs(context).edit().putString("memory", entries.toString()).apply()

    /** Returns entry count, or -1 when rejected as a secret / invalid. */
    fun memoryWrite(context: Context, topic: String, fact: String): Int {
        val t = topic.trim()
        val f = fact.trim()
        if (t.isEmpty() || f.isEmpty()) return -1
        if (Logic.containsSecret("$t $f")) return -1
        val entries = memoryEntries(context)
        for (i in 0 until entries.length()) {
            val e = entries.getJSONObject(i)
            if (e.optString("topic").equals(t, true) &&
                e.optString("fact").equals(f, true)) {
                e.put("date", today())
                saveMemory(context, entries)
                return entries.length()
            }
        }
        entries.put(JSONObject().put("topic", t.take(120)).put("fact", f.take(1000))
            .put("date", today()))
        while (entries.length() > MAX_MEMORY) entries.remove(0)
        saveMemory(context, entries)
        return entries.length()
    }

    fun memorySearch(context: Context, query: String, topicOnly: Boolean): JSONArray {
        val q = query.trim().lowercase(Locale.ROOT)
        val hits = JSONArray()
        val entries = memoryEntries(context)
        for (i in 0 until entries.length()) {
            val e = entries.getJSONObject(i)
            val hay = if (topicOnly) e.optString("topic")
            else e.optString("topic") + " " + e.optString("fact")
            if (q.isEmpty() || hay.lowercase(Locale.ROOT).contains(q)) hits.put(e)
        }
        return hits
    }

    fun memoryTopics(context: Context): Pair<JSONArray, Int> {
        val entries = memoryEntries(context)
        val topics = linkedSetOf<String>()
        for (i in 0 until entries.length())
            topics.add(entries.getJSONObject(i).optString("topic"))
        return JSONArray(topics.toList()) to entries.length()
    }

    // ---- routines / macros ----
    private fun routines(context: Context): JSONObject =
        runCatching { JSONObject(prefs(context).getString("routines", "{}")) }
            .getOrDefault(JSONObject())

    fun routineSave(context: Context, name: String, steps: JSONArray): Boolean {
        val n = name.trim().lowercase(Locale.ROOT)
        if (n.isEmpty() || steps.length() == 0 || steps.length() > 50) return false
        val all = routines(context)
        all.put(n, steps)
        prefs(context).edit().putString("routines", all.toString()).apply()
        return true
    }

    fun routineSteps(context: Context, name: String): JSONArray? =
        routines(context).optJSONArray(name.trim().lowercase(Locale.ROOT))

    fun routineNames(context: Context): JSONArray {
        val names = JSONArray()
        val keys = routines(context).keys()
        while (keys.hasNext()) names.put(keys.next())
        return names
    }

    fun routineDelete(context: Context, name: String): Boolean {
        val all = routines(context)
        val removed = all.remove(name.trim().lowercase(Locale.ROOT)) != null
        if (removed) prefs(context).edit().putString("routines", all.toString()).apply()
        return removed
    }
}

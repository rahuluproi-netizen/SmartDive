package inc.`fun`.joyride

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * On-device storage: audit log, learner records/rules, language preference.
 * Private SharedPreferences only; no secrets in audit.
 */
internal object FeatureStore {
    private const val PREFS = "smartdive_features"
    private const val MAX_AUDIT = 200
    private const val MAX_RECORDS = 200
    private const val MAX_RULES = 100

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun newId(): String = UUID.randomUUID().toString().take(12)

    // ---- audit (type + safe detail only; never bodies/secrets) ----
    fun audit(context: Context, type: String, detail: String = "") {
        val all = auditLog(context)
        all.put(JSONObject().put("at", System.currentTimeMillis())
            .put("type", type).put("detail", detail.take(160)))
        while (all.length() > MAX_AUDIT) all.remove(0)
        prefs(context).edit().putString("audit", all.toString()).apply()
    }

    fun auditLog(context: Context): JSONArray =
        runCatching { JSONArray(prefs(context).getString("audit", "[]")) }
            .getOrDefault(JSONArray())

    // ---- language ----
    fun languageOverride(context: Context): Lang? =
        when (prefs(context).getString("lang_override", "")) {
            "ENGLISH" -> Lang.ENGLISH
            "HINGLISH" -> Lang.HINGLISH
            "BHOJPURI" -> Lang.BHOJPURI
            else -> null
        }

    fun setLanguageOverride(context: Context, lang: Lang?) {
        val e = prefs(context).edit()
        if (lang == null) e.remove("lang_override")
        else e.putString("lang_override", lang.name)
        e.apply()
    }

    fun currentLanguage(context: Context): Lang =
        when (prefs(context).getString("lang_current", "")) {
            "HINGLISH" -> Lang.HINGLISH
            "BHOJPURI" -> Lang.BHOJPURI
            else -> Lang.ENGLISH
        }

    fun setCurrentLanguage(context: Context, lang: Lang) {
        prefs(context).edit().putString("lang_current", lang.name).apply()
    }

    // ---- self-learning ----
    fun records(context: Context): List<Learner.Record> {
        val arr = runCatching {
            JSONArray(prefs(context).getString("learner_records", "[]"))
        }.getOrDefault(JSONArray())
        return (0 until arr.length()).map {
            Learner.Record.fromJson(arr.getJSONObject(it)) }
    }

    fun addRecord(context: Context, record: Learner.Record) {
        val all = records(context).toMutableList()
        all.add(record)
        while (all.size > MAX_RECORDS) all.removeAt(0)
        prefs(context).edit()
            .putString("learner_records", Learner.recordsJson(all).toString())
            .apply()
    }

    fun markLastWrong(context: Context): Learner.Record? {
        val all = records(context).toMutableList()
        val last = all.lastOrNull() ?: return null
        val updated = last.copy(wrong = true, ok = false)
        all[all.lastIndex] = updated
        prefs(context).edit()
            .putString("learner_records", Learner.recordsJson(all).toString())
            .apply()
        audit(context, "action_marked_wrong", updated.action)
        return updated
    }

    fun rules(context: Context): List<Learner.Rule> {
        val arr = runCatching {
            JSONArray(prefs(context).getString("learner_rules", "[]"))
        }.getOrDefault(JSONArray())
        return (0 until arr.length()).map {
            Learner.Rule.fromJson(arr.getJSONObject(it)) }
    }

    private fun saveRules(context: Context, rules: List<Learner.Rule>) {
        prefs(context).edit()
            .putString("learner_rules",
                Learner.rulesJson(rules.takeLast(MAX_RULES)).toString())
            .apply()
    }

    fun addRule(context: Context, rule: Learner.Rule) {
        val all = rules(context).filterNot {
            it.app == rule.app && it.target.equals(rule.target, true)
        }.toMutableList()
        all.add(rule)
        saveRules(context, all)
        audit(context, "learner_rule_added", rule.app + " " + rule.target.take(60))
    }

    fun setRuleEnabled(context: Context, id: String, enabled: Boolean): Boolean {
        val all = rules(context).map {
            if (it.id == id) it.copy(enabled = enabled) else it }
        if (all.none { it.id == id }) return false
        saveRules(context, all)
        audit(context, if (enabled) "learner_rule_enabled"
            else "learner_rule_disabled", id)
        return true
    }

    fun deleteRule(context: Context, id: String): Boolean {
        val all = rules(context)
        val kept = all.filterNot { it.id == id }
        if (kept.size == all.size) return false
        saveRules(context, kept)
        audit(context, "learner_rule_deleted", id)
        return true
    }

    fun stats(context: Context): Learner.Stats = Learner.stats(records(context))
}

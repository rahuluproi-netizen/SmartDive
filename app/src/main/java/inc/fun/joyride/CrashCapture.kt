package inc.`fun`.joyride

import android.content.Context
import org.json.JSONObject

/**
 * Last-crash capture. An uncaught exception is recorded to
 * SharedPreferences BEFORE the default handler runs, so the next launch can
 * show exactly what died (screenshot-able) on the home/welcome crash card.
 * No secrets: exception type/message + top frames only, scrubbed.
 */
internal object CrashCapture {
    private const val PREFS = "smartdive_crash"
    private const val KEY = "last_crash"
    @Volatile private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { record(app, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun record(context: Context, error: Throwable) {
        val text = format(error, BuildConfig.VERSION_NAME,
            System.currentTimeMillis())
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, text).commit()
    }

    fun last(context: Context): String? =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null)?.takeIf { it.isNotBlank() }

    fun clear(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY).apply()
    }

    /** One-line summary for status output (no message body beyond type). */
    fun summary(context: Context): String {
        val text = last(context) ?: return ""
        return parse(text)?.let {
            it.optString("type") + " @ " + it.optString("at")
        } ?: "recorded"
    }

    fun statusJson(context: Context): JSONObject =
        JSONObject().put("last_crash", summary(context))

    // ---- pure format/parse (unit-tested) ----

    fun format(error: Throwable, version: String, atMs: Long): String {
        val frames = error.stackTrace.take(12).joinToString("\n") {
            "at " + it.className + "." + it.methodName +
                "(" + (it.fileName ?: "?") + ":" + it.lineNumber + ")"
        }
        val cause = error.cause?.let {
            "\nCaused by: " + it.javaClass.name + ": " +
                scrub(it.message ?: "")
        } ?: ""
        return JSONObject()
            .put("type", error.javaClass.name)
            .put("message", scrub(error.message ?: ""))
            .put("version", version)
            .put("at", atMs.toString())
            .put("frames", frames + cause)
            .toString()
    }

    fun parse(text: String): JSONObject? =
        runCatching { JSONObject(text) }.getOrNull()

    /** Human-readable, copyable/screenshot-able rendering. */
    fun display(text: String): String {
        val o = parse(text) ?: return text
        return "Smart Dive " + o.optString("version") + " crash\n" +
            o.optString("type") + ": " + o.optString("message") + "\n" +
            o.optString("frames")
    }

    /** Strip anything that looks like a token/key from messages. */
    fun scrub(message: String): String =
        message.replace(Regex("[A-Za-z0-9_\\-]{32,}"), "[redacted]")
            .take(300)
}

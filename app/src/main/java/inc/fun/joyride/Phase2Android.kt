package inc.`fun`.joyride

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Phase-2 Android layer: on-device persistence for skills, app maps and
 * scheduled tasks, AlarmManager scheduling (exact when Android allows,
 * honest inexact fallback), boot reschedule and missed-task handling.
 * Everything stays in private SharedPreferences; no screen/message
 * content is stored. Scheduled goals run through TaskEngine, so risky
 * steps still pause for confirmation and are never auto-sent.
 */
internal object Phase2Store {
    private const val PREFS = "phase2_store"
    private val lock = Any()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(
            PREFS, Context.MODE_PRIVATE)

    // ---- skills ----
    fun skills(context: Context): List<Phase2.Skill> = synchronized(lock) {
        val arr = runCatching { JSONArray(
            prefs(context).getString("skills", "[]")) }
            .getOrDefault(JSONArray())
        (0 until arr.length()).mapNotNull {
            arr.optJSONObject(it)?.let { o -> Phase2.Skill.fromJson(o) } }
    }

    fun saveSkill(context: Context, skill: Phase2.Skill): Phase2.Skill =
        synchronized(lock) {
            val all = Phase2.upsertSkill(skills(context), skill)
            prefs(context).edit().putString("skills",
                JSONArray(all.map { it.toJson() }).toString()).apply()
            skill
        }

    fun deleteSkill(context: Context, name: String): Boolean =
        synchronized(lock) {
            val key = Phase2.normalize(name)
            val all = skills(context)
            val kept = all.filter { Phase2.normalize(it.name) != key }
            if (kept.size != all.size) prefs(context).edit().putString(
                "skills", JSONArray(kept.map { it.toJson() }).toString())
                .apply()
            kept.size != all.size
        }

    fun renameSkill(context: Context, oldName: String,
                    newName: String): Boolean {
        val clean = Phase2.cleanSkillName(newName) ?: return false
        val skill = skills(context).firstOrNull {
            Phase2.normalize(it.name) == Phase2.normalize(oldName) }
            ?: return false
        if (skills(context).any {
                Phase2.normalize(it.name) == clean &&
                    Phase2.normalize(it.name) != Phase2.normalize(oldName) })
            return false
        deleteSkill(context, oldName)
        saveSkill(context, skill.copy(name = clean))
        return true
    }

    /** Save the last successful task (or a given trace) as a skill. */
    fun saveSkillFromTrace(context: Context, name: String,
                           trace: JSONObject? = null): Phase2.Skill? {
        val clean = Phase2.cleanSkillName(name) ?: return null
        val t = trace ?: run {
            val traces = Store.taskTraces(context)
            var found: JSONObject? = null
            for (i in traces.length() - 1 downTo 0) {
                val item = traces.optJSONObject(i) ?: continue
                if (item.optBoolean("success")) { found = item; break }
            }
            found
        } ?: return null
        if (!t.optBoolean("success")) return null
        val goal = t.optString("goal").trim()
        if (goal.isEmpty()) return null
        fun list(key: String): List<String> {
            val a = t.optJSONArray(key) ?: return emptyList()
            return (0 until a.length()).map { a.optString(it) }
                .filter { it.isNotBlank() }
        }
        return saveSkill(context, Phase2.Skill(clean, goal,
            list("steps"), list("apps"), System.currentTimeMillis()))
    }

    fun runSkill(context: Context, skill: Phase2.Skill): JSONObject {
        val result = TaskEngine.start(context, skill.goal,
            skill.plannerHint(), Speed.skillKey(skill.name))
        if (result.optBoolean("ok")) {
            saveSkill(context, skill.copy(
                runCount = skill.runCount + 1,
                lastRunAt = System.currentTimeMillis()))
        }
        return result
    }

    // ---- app maps ----
    fun appMap(context: Context): List<Phase2.MapEntry> =
        synchronized(lock) {
            val arr = runCatching { JSONArray(
                prefs(context).getString("app_map", "[]")) }
                .getOrDefault(JSONArray())
            (0 until arr.length()).mapNotNull {
                arr.optJSONObject(it)?.let { o ->
                    Phase2.MapEntry.fromJson(o) } }
        }

    private fun saveAppMap(context: Context,
                           entries: List<Phase2.MapEntry>) {
        prefs(context).edit().putString("app_map",
            JSONArray(entries.map { it.toJson() }).toString()).apply()
    }

    fun learnElement(context: Context, pkg: String,
                     el: TaskPlan.Element, screenW: Int, screenH: Int,
                     sig: String) {
        val entry = Phase2.entryFrom(pkg, el, screenW, screenH, sig,
            System.currentTimeMillis()) ?: return
        synchronized(lock) {
            saveAppMap(context, Phase2.upsertMap(appMap(context), entry))
        }
    }

    fun invalidateMapEntry(context: Context, key: String) {
        synchronized(lock) {
            saveAppMap(context,
                Phase2.invalidateMap(appMap(context), key))
        }
    }

    fun appMapCount(context: Context): Int = appMap(context).size

    fun clearAppMap(context: Context) {
        synchronized(lock) {
            prefs(context).edit().remove("app_map").apply()
        }
    }

    // ---- schedules ----
    fun schedules(context: Context): List<Phase2.Schedule> =
        synchronized(lock) {
            val arr = runCatching { JSONArray(
                prefs(context).getString("schedules", "[]")) }
                .getOrDefault(JSONArray())
            (0 until arr.length()).mapNotNull {
                arr.optJSONObject(it)?.let { o ->
                    Phase2.Schedule.fromJson(o) } }
                .sortedBy { it.nextFireAt }
        }

    private fun saveSchedules(context: Context,
                              all: List<Phase2.Schedule>) {
        prefs(context).edit().putString("schedules",
            JSONArray(all.map { it.toJson() }).toString()).apply()
    }

    fun upsertSchedule(context: Context, schedule: Phase2.Schedule) {
        synchronized(lock) {
            saveSchedules(context, schedules(context)
                .filter { it.id != schedule.id } + schedule)
        }
    }

    fun deleteSchedule(context: Context, id: String): Boolean =
        synchronized(lock) {
            val all = schedules(context)
            val kept = all.filter { it.id != id }
            if (kept.size != all.size) saveSchedules(context, kept)
            kept.size != all.size
        }

    /** Create from a spoken/typed phrase. Returns schedule or error. */
    fun createSchedule(context: Context,
                       phrase: String): Pair<Phase2.Schedule?, String> {
        val parsed = Phase2.parseSchedule(phrase)
            ?: return null to "I could not find a time in that. Try: " +
                "kal 9 baje WhatsApp kholo, or har raat 10 baje " +
                "brightness kam karo."
        val now = System.currentTimeMillis()
        val fireAt = Phase2.nextFireAt(parsed, now)
        if (fireAt < 0) return null to
            "That time today has already passed."
        if (schedules(context).size >= 50)
            return null to "Too many scheduled tasks (max 50)."
        val schedule = Phase2.Schedule(
            id = "s" + now.toString(36) + (now % 997),
            goal = parsed.goal, hour = parsed.hour,
            minute = parsed.minute, recurrence = parsed.recurrence,
            nextFireAt = fireAt, createdAt = now)
        upsertSchedule(context, schedule)
        val armed = Phase2Alarms.arm(context, schedule)
        val saved = schedule.copy(exact = armed)
        upsertSchedule(context, saved)
        return saved to ""
    }
}

internal object Phase2Alarms {
    private const val CHANNEL = "phase2_tasks"

    fun canExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = context.getSystemService(AlarmManager::class.java)
            ?: return false
        return runCatching { am.canScheduleExactAlarms() }
            .getOrDefault(false)
    }

    private fun pendingIntent(context: Context,
                              schedule: Phase2.Schedule): PendingIntent {
        val intent = Intent(context, ScheduleReceiver::class.java)
            .setAction("inc.fun.joyride.SCHEDULE_FIRE")
            .putExtra("schedule_id", schedule.id)
        return PendingIntent.getBroadcast(context,
            schedule.id.hashCode() and 0x3fffffff, intent,
            PendingIntent.FLAG_IMMUTABLE or
                PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** Arm one alarm. Returns true when exact, false on the honest
     *  inexact fallback (Android may deliver it a few minutes late). */
    fun arm(context: Context, schedule: Phase2.Schedule): Boolean {
        val am = context.getSystemService(AlarmManager::class.java)
            ?: return false
        val pi = pendingIntent(context, schedule)
        return try {
            if (canExact(context)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                    schedule.nextFireAt, pi)
                true
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                    schedule.nextFireAt, pi)
                false
            }
        } catch (e: SecurityException) {
            runCatching {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                    schedule.nextFireAt, pi)
            }
            false
        }
    }

    fun cancel(context: Context, schedule: Phase2.Schedule) {
        val am = context.getSystemService(AlarmManager::class.java)
        runCatching { am?.cancel(pendingIntent(context, schedule)) }
    }

    fun armAll(context: Context) {
        for (s in Phase2Store.schedules(context)) {
            val exact = arm(context, s)
            if (exact != s.exact)
                Phase2Store.upsertSchedule(context, s.copy(exact = exact))
        }
    }

    fun notify(context: Context, title: String, text: String,
               goal: String = "") {
        val nm = context.getSystemService(NotificationManager::class.java)
            ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL,
            "Scheduled tasks", NotificationManager.IMPORTANCE_HIGH)
            .apply { description = "Scheduled task reminders" })
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (goal.isNotEmpty()) open.putExtra("run_goal", goal)
        val pi = PendingIntent.getActivity(context,
            (title + text).hashCode() and 0x3fffffff, open,
            PendingIntent.FLAG_IMMUTABLE or
                PendingIntent.FLAG_UPDATE_CURRENT)
        val note = android.app.Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.notification_cursor)
            .setContentTitle(title).setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle()
                .bigText(text))
            .setContentIntent(pi).setAutoCancel(true).build()
        runCatching {
            nm.notify((title + text).hashCode() and 0x3fffffff, note)
        }
    }

    /**
     * Claim a due schedule exactly once: advance daily / remove one-off
     * BEFORE running so alarm + app-start can never double-fire.
     */
    fun claimDue(context: Context, id: String): Phase2.Schedule? {
        val schedule = Phase2Store.schedules(context)
            .firstOrNull { it.id == id } ?: return null
        val now = System.currentTimeMillis()
        if (schedule.recurrence == Phase2.Recurrence.DAILY) {
            val next = Phase2.advanceDaily(schedule, now)
            val updated = schedule.copy(nextFireAt = next)
            Phase2Store.upsertSchedule(context, updated)
            val exact = arm(context, updated)
            if (exact != updated.exact) Phase2Store.upsertSchedule(
                context, updated.copy(exact = exact))
        } else {
            Phase2Store.deleteSchedule(context, id)
        }
        return schedule
    }

    /** Fire a claimed schedule: notify, start a session if needed, then
     *  run. Simple safe commands dispatch directly; everything else (and
     *  anything risky) goes through TaskEngine's confirm gate. */
    fun fire(context: Context, schedule: Phase2.Schedule) {
        val app = context.applicationContext
        notify(app, "Scheduled task", schedule.goal, schedule.goal)
        Thread({
            try {
                if (TaskEngine.executor == null)
                    ClaudeForeground.start(app, stay = true)
                val deadline = System.currentTimeMillis() + 15_000
                while (TaskEngine.executor == null &&
                    System.currentTimeMillis() < deadline)
                    Thread.sleep(80)
                val exec = TaskEngine.executor
                if (exec == null) {
                    notify(app, "Scheduled task needs you",
                        "Tap to run: " + schedule.goal, schedule.goal)
                    return@Thread
                }
                val risky = TaskPlan.isRisky(schedule.goal, "",
                    JSONObject(), false)
                val intent = Logic.parseVoice(schedule.goal)
                if (!risky && intent is Logic.VoiceIntent.Command) {
                    val result = runCatching { exec(intent.command) }
                        .getOrNull()
                    if (result?.optBoolean("ok") == true) return@Thread
                }
                val started = TaskEngine.start(app, schedule.goal)
                if (!started.optBoolean("ok")) {
                    notify(app, "Scheduled task needs you",
                        started.optString("error",
                            "Tap to run: " + schedule.goal),
                        schedule.goal)
                }
            } catch (e: Exception) {
                Log.w("Phase2", "scheduled fire failed: " +
                    e.javaClass.simpleName)
            }
        }, "phase2-schedule").apply { isDaemon = true; start() }
    }

    /** Boot / app-start: reschedule everything, handle missed honestly. */
    fun onDeviceReady(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        for (schedule in Phase2Store.schedules(app)) {
            when (Phase2.missedAction(schedule, now)) {
                Phase2.MissedAction.KEEP -> {
                    val exact = arm(app, schedule)
                    if (exact != schedule.exact) Phase2Store
                        .upsertSchedule(app, schedule.copy(exact = exact))
                }
                Phase2.MissedAction.FIRE_NOW ->
                    claimDue(app, schedule.id)?.let { fire(app, it) }
                Phase2.MissedAction.ADVANCE_DAILY -> {
                    val next = Phase2.advanceDaily(schedule, now)
                    val updated = schedule.copy(nextFireAt = next)
                    Phase2Store.upsertSchedule(app, updated)
                    arm(app, updated)
                    notify(app, "Missed scheduled task",
                        "Skipped (phone was off or busy): " +
                            schedule.goal + ". Next run is scheduled.")
                }
                Phase2.MissedAction.DROP_MISSED -> {
                    Phase2Store.deleteSchedule(app, schedule.id)
                    cancel(app, schedule)
                    notify(app, "Missed scheduled task",
                        "Skipped because its time passed: " +
                            schedule.goal, schedule.goal)
                }
            }
        }
    }
}

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("schedule_id") ?: return
        Phase2Alarms.claimDue(context, id)?.let {
            Phase2Alarms.fire(context, it)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Phase2Alarms.onDeviceReady(context)
        }
    }
}

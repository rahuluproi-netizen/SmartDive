package inc.`fun`.joyride

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class Phase2Test {
    private val tz = TimeZone.getTimeZone("Asia/Kolkata")

    private fun at(day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun skill(name: String) = Phase2.Skill(name, "goal for $name",
        listOf("Open app", "Tap thing"), listOf("WhatsApp"), 1L)

    // ---- skills ----
    @Test fun skillSavePhrases() {
        assertEquals("morning routine", Phase2.parseSkillSave(
            "isko morning routine naam se save karo"))
        assertEquals("morning routine", Phase2.parseSkillSave(
            "ise morning routine naam se save kar do"))
        assertEquals("night mode", Phase2.parseSkillSave(
            "save this as night mode"))
        assertEquals("gym time", Phase2.parseSkillSave(
            "gym time naam se save karo"))
        assertNull(Phase2.parseSkillSave("whatsapp kholo"))
        assertNull(Phase2.parseSkillSave("save karo"))
    }

    @Test fun skillRunMatching() {
        val skills = listOf(skill("morning routine"), skill("morning"),
            skill("night mode"))
        assertEquals("morning routine", Phase2.matchSkillRun(
            "morning routine chalao", skills)?.name)
        assertEquals("night mode", Phase2.matchSkillRun(
            "run night mode", skills)?.name)
        assertEquals("morning", Phase2.matchSkillRun(
            "morning skill chalao", skills)?.name)
        // Plain mention without a run verb must not fire.
        assertNull(Phase2.matchSkillRun("morning routine accha hai",
            skills))
        // Save phrase is not a run.
        assertNull(Phase2.matchSkillRun(
            "isko morning routine naam se save karo", skills))
        assertNull(Phase2.matchSkillRun("unknown thing chalao", skills))
    }

    @Test fun skillUpsertAndJson() {
        var skills = listOf(skill("a"))
        skills = Phase2.upsertSkill(skills, skill("A"))
        assertEquals(1, skills.size)
        val round = Phase2.Skill.fromJson(skill("morning routine")
            .copy(runCount = 3).toJson())
        assertEquals("morning routine", round?.name)
        assertEquals(3, round?.runCount)
        assertTrue(round!!.plannerHint().contains("Re-plan"))
        assertNull(Phase2.cleanSkillName("x"))
        assertNull(Phase2.cleanSkillName("my password is abc"))
    }

    // ---- app maps ----
    private fun el(label: String, cx: Int, cy: Int, desc: String = "",
                   viewId: String = "", clickable: Boolean = true,
                   editable: Boolean = false) = TaskPlan.Element(
        index = 0, label = label, role = "button", centerX = cx,
        centerY = cy, clickable = clickable, editable = editable,
        checkable = false, checked = false, scrollable = false,
        enabled = true, viewId = viewId, desc = desc,
        left = cx - 50, top = cy - 50, right = cx + 50, bottom = cy + 50)

    @Test fun appMapLearnLookupVerifyInvalidate() {
        val send = el("Send", 900, 2000, viewId = "com.x:id/send_btn")
        val entry = Phase2.entryFrom("com.x", send, 1080, 2400,
            "sig1", 1000L)
        assertNotNull(entry)
        var entries = Phase2.upsertMap(emptyList(), entry!!)
        entries = Phase2.upsertMap(entries,
            entry.copy(lastSeen = 2000L))
        assertEquals(1, entries.size)
        assertEquals(2, entries[0].success)
        val found = Phase2.lookupMap(entries, "com.x", "send", "sig1")
        assertNotNull(found)
        // Fresh element near learned spot verifies.
        assertNotNull(Phase2.verifyMapEntry(found!!,
            listOf(el("Send", 910, 2010)), 1080, 2400))
        // Moved far away: no verify (caller invalidates).
        assertNull(Phase2.verifyMapEntry(found,
            listOf(el("Send", 100, 300)), 1080, 2400))
        // Different label at same spot: no verify.
        assertNull(Phase2.verifyMapEntry(found,
            listOf(el("Delete", 900, 2000)), 1080, 2400))
        entries = Phase2.invalidateMap(entries, found.key)
        assertTrue(entries.isEmpty())
        assertNull(Phase2.lookupMap(entries, "com.x", "send"))
    }

    @Test fun appMapPrivacyAndCap() {
        // Message-like long labels and typed text are never learned.
        assertFalse(Phase2.learnable(el(
            "hello this is a long message body from a chat", 100, 100)))
        assertFalse(Phase2.learnable(el("my secret typed text", 100, 100,
            editable = true)))
        assertTrue(Phase2.learnable(el("", 100, 100,
            desc = "Type a message", editable = true)))
        assertFalse(Phase2.learnable(el("123456789", 100, 100)))
        var entries = emptyList<Phase2.MapEntry>()
        for (i in 0 until 20) {
            val e = Phase2.entryFrom("com.x", el("Item$i", 100 + i, 100),
                1080, 2400, "s", i.toLong())!!
            entries = Phase2.upsertMap(entries, e, cap = 10)
        }
        assertEquals(10, entries.size)
        assertEquals(10L, entries.minOf { it.lastSeen }) // LRU eviction
    }

    @Test fun screenSignatureStable() {
        val a = Phase2.screenSignature("com.x",
            listOf(el("Send", 1, 1), el("Attach", 2, 2)))
        val b = Phase2.screenSignature("com.x",
            listOf(el("Attach", 9, 9), el("Send", 8, 8)))
        assertEquals(a, b)
        assertFalse(a == Phase2.screenSignature("com.y",
            listOf(el("Send", 1, 1))))
    }

    // ---- schedules ----
    @Test fun scheduleParsing() {
        val kal = Phase2.parseSchedule("kal 9 baje WhatsApp kholo")
        assertNotNull(kal)
        assertEquals(9, kal!!.hour)
        assertEquals(Phase2.Recurrence.ONCE, kal.recurrence)
        assertEquals(1, kal.dayOffset)
        assertTrue(kal.goal.contains("whatsapp"))

        val nightly = Phase2.parseSchedule(
            "har raat 10 baje brightness kam karo")
        assertEquals(22, nightly!!.hour)
        assertEquals(Phase2.Recurrence.DAILY, nightly.recurrence)
        assertEquals("brightness kam karo", nightly.goal)

        val morning = Phase2.parseSchedule("har subah 7 baje news kholo")
        assertEquals(7, morning!!.hour)
        assertEquals(Phase2.Recurrence.DAILY, morning.recurrence)

        val english = Phase2.parseSchedule("tomorrow 9 am open gmail")
        assertEquals(9, english!!.hour)
        assertEquals(1, english.dayOffset)
        assertTrue(english.goal.contains("gmail"))

        val pm = Phase2.parseSchedule("every night 10:30 pm volume kam karo")
        assertEquals(22, pm!!.hour)
        assertEquals(30, pm.minute)
        assertEquals(Phase2.Recurrence.DAILY, pm.recurrence)

        val words = Phase2.parseSchedule("kal nau baje alarm lagao")
        assertEquals(9, words!!.hour)

        // No time marker: not a schedule.
        assertNull(Phase2.parseSchedule("brightness 50 karo"))
        assertNull(Phase2.parseSchedule("whatsapp kholo"))
        assertNull(Phase2.parseSchedule("kal whatsapp kholo"))
    }

    @Test fun scheduleNextFireAndRecurrence() {
        val now = at(22, 20, 0) // 22 Dec 8 PM IST
        val tomorrow9 = Phase2.parseSchedule("kal 9 baje whatsapp kholo")!!
        assertEquals(at(23, 9, 0), Phase2.nextFireAt(tomorrow9, now, tz))
        val nightly = Phase2.parseSchedule(
            "har raat 10 baje brightness kam karo")!!
        assertEquals(at(22, 22, 0), Phase2.nextFireAt(nightly, now, tz))
        // After tonight's run, daily advances to tomorrow.
        val after = at(22, 22, 5)
        assertEquals(at(23, 22, 0), Phase2.nextFireAt(nightly, after, tz))
        val schedule = Phase2.Schedule("s1", nightly.goal, 22, 0,
            Phase2.Recurrence.DAILY, at(22, 22, 0))
        assertEquals(at(23, 22, 0),
            Phase2.advanceDaily(schedule, after, tz))
        // Bare time already past today -> tomorrow.
        val bare = Phase2.parseSchedule("9 baje whatsapp kholo")!!
        assertEquals(at(23, 9, 0), Phase2.nextFireAt(bare, now, tz))
        // Explicit today in the past -> rejected.
        val today = Phase2.parseSchedule("aaj 9 baje whatsapp kholo")!!
        assertEquals(-1L, Phase2.nextFireAt(today, now, tz))
        // AM/PM edges.
        assertEquals(0, Phase2.parseSchedule(
            "tomorrow 12 am open gmail")!!.hour)
        assertEquals(12, Phase2.parseSchedule(
            "tomorrow 12 pm open gmail")!!.hour)
    }

    @Test fun missedTaskPolicy() {
        val now = at(23, 10, 0)
        fun sched(rec: Phase2.Recurrence, fire: Long) =
            Phase2.Schedule("s", "goal", 9, 0, rec, fire)
        assertEquals(Phase2.MissedAction.KEEP, Phase2.missedAction(
            sched(Phase2.Recurrence.ONCE, at(23, 11, 0)), now))
        assertEquals(Phase2.MissedAction.FIRE_NOW, Phase2.missedAction(
            sched(Phase2.Recurrence.ONCE, at(23, 9, 45)), now))
        assertEquals(Phase2.MissedAction.DROP_MISSED,
            Phase2.missedAction(
                sched(Phase2.Recurrence.ONCE, at(23, 6, 0)), now))
        assertEquals(Phase2.MissedAction.ADVANCE_DAILY,
            Phase2.missedAction(
                sched(Phase2.Recurrence.DAILY, at(22, 22, 0)), now))
    }

    // ---- frame policy ----
    @Test fun adaptiveFramePolicy() {
        assertEquals(120L, Phase2.FramePolicy.intervalMs(true, 500, 0))
        assertEquals(200L, Phase2.FramePolicy.intervalMs(true, 5000, 0))
        assertEquals(240L, Phase2.FramePolicy.intervalMs(false, 500, 0))
        assertTrue(Phase2.FramePolicy.intervalMs(false, 20000, 20) >
            Phase2.FramePolicy.intervalMs(false, 500, 0))
        // Unchanged frames are not encoded until heartbeat.
        assertFalse(Phase2.FramePolicy.shouldEncode(
            1000, 0, changed = false, taskRunning = false,
            msSinceChange = 5000, unchangedStreak = 5))
        assertTrue(Phase2.FramePolicy.shouldEncode(
            3000, 0, changed = false, taskRunning = false,
            msSinceChange = 5000, unchangedStreak = 5))
        assertTrue(Phase2.FramePolicy.shouldEncode(
            1000, 0, changed = true, taskRunning = true,
            msSinceChange = 0, unchangedStreak = 0))
        // Interval gate still applies to changed frames.
        assertFalse(Phase2.FramePolicy.shouldEncode(
            50, 0, changed = true, taskRunning = true,
            msSinceChange = 0, unchangedStreak = 0))
    }

    // ---- push to talk ----
    @Test fun pushToTalkStates() {
        assertEquals(Phase2.PttAction.NEED_PERMISSION,
            Phase2.pushToTalkAction(false, false, false, false))
        assertEquals(Phase2.PttAction.MUTED,
            Phase2.pushToTalkAction(true, true, true, false))
        assertEquals(Phase2.PttAction.STOP_LISTENING,
            Phase2.pushToTalkAction(true, false, true, true))
        assertEquals(Phase2.PttAction.START_LISTENING,
            Phase2.pushToTalkAction(true, false, true, false))
        assertEquals(Phase2.PttAction.START_SESSION_THEN_LISTEN,
            Phase2.pushToTalkAction(true, false, false, false))
        assertTrue(Phase2.WAKE_WORD_NOTE.contains("No always-on"))
    }

    // ---- icon-only scoring / sparse grounding ----
    @Test fun iconOnlyScoring() {
        val nodes = JSONArray()
            .put(JSONObject().put("text", "").put("desc", "Send")
                .put("class", "android.widget.ImageButton")
                .put("view_id", "com.x:id/send_btn")
                .put("bounds", JSONObject().put("center_x", 900)
                    .put("center_y", 2000).put("left", 850)
                    .put("top", 1950).put("right", 950)
                    .put("bottom", 2050))
                .put("clickable", true).put("enabled", true))
            .put(JSONObject().put("text", "").put("desc", "")
                .put("class", "android.widget.ImageButton")
                .put("view_id", "com.x:id/attach_btn")
                .put("bounds", JSONObject().put("center_x", 100)
                    .put("center_y", 2000).put("left", 50)
                    .put("top", 1950).put("right", 150)
                    .put("bottom", 2050))
                .put("clickable", true).put("enabled", true))
        val els = TaskPlan.elementIndex(nodes)
        assertEquals(2, els.size)
        assertEquals("Send", els[0].label)
        assertEquals("Send", TaskPlan.resolveElement(els, null,
            "send", "button")?.label)
        // View-id alone can resolve an unlabeled icon.
        assertEquals("com.x:id/attach_btn",
            TaskPlan.resolveElement(els, null, "attach", "")?.viewId)
        assertTrue(TaskPlan.needsScreenshotGrounding(els))
        val rich = (0 until 12).map { el("Item$it", it * 10, it * 10) }
        assertFalse(TaskPlan.needsScreenshotGrounding(rich))
    }
}

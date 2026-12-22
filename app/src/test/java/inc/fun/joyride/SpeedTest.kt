package inc.`fun`.joyride

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedTest {

    // ---- wait logic ----

    @Test fun awaitConditionReadyImmediately() {
        var sleeps = 0
        val out = Speed.awaitCondition(1000, 60, { false }, { true },
            now = { 0L }, sleep = { sleeps++ })
        assertEquals(Speed.WaitOutcome.READY, out)
        assertEquals(0, sleeps)
    }

    @Test fun awaitConditionPollsUntilReady() {
        var now = 0L; var checks = 0
        val out = Speed.awaitCondition(1000, 60, { false },
            { ++checks >= 4 }, now = { now },
            sleep = { now += it })
        assertEquals(Speed.WaitOutcome.READY, out)
        assertEquals(180L, now) // 3 poll slices, no fixed settle
    }

    @Test fun awaitConditionTimesOut() {
        var now = 0L
        val out = Speed.awaitCondition(200, 60, { false }, { false },
            now = { now }, sleep = { now += it })
        assertEquals(Speed.WaitOutcome.TIMEOUT, out)
        assertTrue(now >= 200)
    }

    @Test fun cancelDuringWaitIsResponsive() {
        var now = 0L
        val out = Speed.awaitCondition(10_000, 50,
            { now >= 120 }, { false },
            now = { now }, sleep = { now += it })
        assertEquals(Speed.WaitOutcome.CANCELLED, out)
        assertTrue("cancel within one poll slice", now <= 170)
    }

    @Test fun screenEventsWakeWaiter() {
        val gen = Speed.ScreenEvents.generation()
        val t = Thread {
            Thread.sleep(30)
            Speed.ScreenEvents.notifyChanged()
        }.apply { isDaemon = true; start() }
        val started = System.currentTimeMillis()
        assertTrue(Speed.ScreenEvents.awaitChange(gen, 5000))
        assertTrue(System.currentTimeMillis() - started < 2000)
        t.join(1000)
        // No event: bounded timeout, not a hang.
        assertFalse(Speed.ScreenEvents.awaitChange(
            Speed.ScreenEvents.generation(), 60))
    }

    @Test fun settleCeilingsByKind() {
        assertTrue(Speed.settleTimeoutMs("open_app", true) >
            Speed.settleTimeoutMs("tap_text", true))
        assertTrue(Speed.settleTimeoutMs("tap_text", true) >
            Speed.settleTimeoutMs("tap_text", false))
        assertEquals(0L, Speed.minSettleMs("wait_for"))
        assertTrue(Speed.minSettleMs("tap_text") in 1..300)
    }

    // ---- verify gating ----

    private fun step(kind: String, expect: TaskPlan.Expect =
        TaskPlan.Expect()) = TaskPlan.Step(kind, kind, JSONObject(),
        expect, false, "")

    @Test fun deterministicKindsSkipModelVerify() {
        for (kind in listOf("volume", "brightness", "qs_tile", "back",
                "home", "scroll", "notifications", "quick_settings")) {
            val v = Speed.localVerdict(step(kind),
                TaskPlan.Verdict.INCONCLUSIVE, true)
            assertEquals(kind, TaskPlan.Verdict.PASS, v)
            assertFalse(Speed.needsModelVerify(step(kind),
                TaskPlan.Verdict.INCONCLUSIVE, 0))
        }
    }

    @Test fun visualInconclusiveMayAskModelBounded() {
        assertTrue(Speed.needsModelVerify(step("tap_text"),
            TaskPlan.Verdict.INCONCLUSIVE, 0))
        assertFalse(Speed.needsModelVerify(step("tap_text"),
            TaskPlan.Verdict.INCONCLUSIVE,
            Speed.MAX_MODEL_VERIFIES))
        assertFalse(Speed.needsModelVerify(step("tap_text"),
            TaskPlan.Verdict.PASS, 0))
        assertFalse(Speed.needsModelVerify(step("tap_text"),
            TaskPlan.Verdict.FAIL, 0))
        // Failed dispatch never becomes a local pass.
        assertEquals(TaskPlan.Verdict.INCONCLUSIVE,
            Speed.localVerdict(step("volume"),
                TaskPlan.Verdict.INCONCLUSIVE, false))
    }

    // ---- plan cache ----

    private fun plan(title: String = "Open WhatsApp") =
        TaskPlan.parsePlan(
            """{"summary":"s","steps":[{"title":"$title",""" +
            """"kind":"open_app","args":{"app_name":"WhatsApp"},""" +
            """"expect":{"package_contains":"whatsapp"}}]}""")

    @Test fun cacheHitMissAndKeyNormalization() {
        val cache = Speed.PlanCache()
        val key = Speed.cacheKey("WhatsApp  kholo!", "com.example")
        assertEquals(key,
            Speed.cacheKey("whatsapp kholo", "COM.EXAMPLE"))
        assertNull(cache.get(key, now = 1000))
        cache.put(key, plan(), now = 1000)
        val hit = cache.get(key, now = 2000)
        assertNotNull(hit)
        assertEquals(1, hit!!.steps.size)
        assertEquals("open_app", hit.steps[0].kind)
        // Different foreground app = different entry.
        assertNull(cache.get(
            Speed.cacheKey("whatsapp kholo", "com.other"), now = 2000))
    }

    @Test fun cacheInvalidateAndTtlAndCap() {
        val cache = Speed.PlanCache(cap = 2, ttlMs = 1000)
        cache.put("a", plan(), now = 0)
        cache.invalidate("a")
        assertNull(cache.get("a", now = 10))
        cache.put("a", plan(), now = 0)
        assertNull("expired", cache.get("a", now = 2000))
        cache.put("a", plan(), now = 0)
        cache.put("b", plan(), now = 0)
        cache.put("c", plan(), now = 0)
        assertEquals(2, cache.size())
        assertNull("eldest evicted", cache.get("a", now = 10))
        assertNotNull(cache.get("c", now = 10))
    }

    @Test fun cachedPlanRevalidatesFirstStep() {
        val tapPlan = TaskPlan.parsePlan(
            """{"summary":"s","steps":[{"title":"Tap Aman",""" +
            """"kind":"tap_text","args":{"text":"Aman"}}]}""")
        val withAman = TaskPlan.ScreenState("com.whatsapp",
            listOf("Aman", "Chats"), emptyList())
        val without = TaskPlan.ScreenState("com.whatsapp",
            listOf("Chats"), emptyList())
        assertTrue(Speed.firstStepRevalidates(tapPlan, withAman))
        assertFalse(Speed.firstStepRevalidates(tapPlan, without))
        // Open-app first steps are screen-independent.
        assertTrue(Speed.firstStepRevalidates(plan(), without))
    }

    @Test fun skillKeyStable() {
        assertEquals(Speed.skillKey("Morning Routine"),
            Speed.skillKey("morning  routine"))
        assertTrue(Speed.skillKey("x").startsWith("skill:"))
    }

    // ---- fast-path routing ----

    @Test fun fastPathSimpleGoals() {
        val open = Speed.fastPathPlan("whatsapp kholo")
        assertNotNull(open)
        assertEquals(1, open!!.steps.size)
        assertEquals("open_app", open.steps[0].kind)
        assertEquals("whatsapp",
            open.steps[0].expect.packageContains)
        assertEquals("volume",
            Speed.fastPathPlan("volume badhao")!!.steps[0].kind)
        assertEquals("qs_tile",
            Speed.fastPathPlan("wifi on karo")!!.steps[0].kind)
        assertEquals("home",
            Speed.fastPathPlan("home jao")!!.steps[0].kind)
    }

    @Test fun fastPathTwoSteps() {
        val two = Speed.fastPathPlan(
            "whatsapp kholo aur volume badhao")
        assertNotNull(two)
        assertEquals(2, two!!.steps.size)
        assertEquals("open_app", two.steps[0].kind)
        assertEquals("volume", two.steps[1].kind)
    }

    @Test fun fastPathRejectsComplexAndRisky() {
        assertNull(Speed.fastPathPlan(
            "whatsapp par aman ko photo bhejo"))
        assertNull(Speed.fastPathPlan(
            "settings me jaake battery percentage on karo"))
        assertNull(Speed.fastPathPlan("delete this chat"))
        assertNull(Speed.fastPathPlan(
            "whatsapp kholo aur aman ko message karo"))
        assertNull(Speed.fastPathPlan(""))
        assertNull(Speed.fastPathPlan("kuch ajeeb sa kaam xyz"))
    }

    // ---- compact payload + timing ----

    @Test fun compactElementsPrioritizesInteractive() {
        fun el(i: Int, label: String, clickable: Boolean) =
            TaskPlan.Element(i, label, "text", 100, 100, clickable,
                false, false, false, false, true, "")
        val many = (0 until 100).map {
            el(it, if (it % 10 == 0) "Tap$it" else "",
                it % 10 == 0) }
        val compact = Speed.compactElements(many, 48)
        assertEquals(48, compact.size)
        assertTrue(compact.count { it.clickable } >= 10)
        assertEquals(compact.map { it.index }.sorted(),
            compact.map { it.index })
        assertEquals(3, Speed.compactElements(many.take(3), 48).size)
    }

    @Test fun timingSummaryAggregates() {
        val t = Speed.Timing()
        t.planMs = 120; t.verifyMs = 0; t.plannerCalls = 1
        t.cacheHit = true
        t.recordStep(300); t.recordStep(250)
        val line = t.summary(800)
        assertTrue(line.contains("plan=120ms"))
        assertTrue(line.contains("steps=[300, 250]ms"))
        assertTrue(line.contains("total=800ms"))
        assertTrue(line.contains("cache=hit"))
        assertTrue(line.contains("planner_calls=1"))
        assertTrue(line.contains("verify_calls=0"))
    }

    @Test fun cursorGlideFasterButDistanceAware() {
        val near = CursorBus.travelFor(10f, 2.625f)
        val far = CursorBus.travelFor(2000f, 2.625f)
        assertTrue(near in 90..260)
        assertTrue(far in 90..260)
        assertTrue(far > near)
    }
}

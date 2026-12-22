package inc.`fun`.joyride

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TaskEngineTest {
    private fun planJson(steps: String) =
        """{"summary":"test","steps":[$steps]}"""

    @Test fun parsesValidPlan() {
        val plan = TaskPlan.parsePlan(planJson(
            """{"title":"Open WhatsApp","kind":"open_app","args":{"app_name":"WhatsApp"},"expect":{"package_contains":"whatsapp"}},""" +
            """{"title":"Tap Aman","kind":"tap_text","args":{"text":"Aman"},"expect":{"text_present":"Aman"}}"""))
        assertEquals(2, plan.steps.size)
        assertEquals("open_app", plan.steps[0].kind)
        assertFalse(plan.steps[0].risky)
    }

    @Test fun parsesFencedPlanAndFlatArgs() {
        val plan = TaskPlan.parsePlan("```json\n" + planJson(
            """{"title":"Open Settings","kind":"open_app","app_name":"Settings"}""") +
            "\n```")
        assertEquals("Settings", plan.steps[0].args.optString("app_name"))
    }

    @Test fun rejectsMalformedAndUnknown() {
        for (bad in listOf("not json", "{}", """{"steps":[]}""",
            planJson("""{"title":"x","kind":"gemini_set_key","args":{}}"""),
            planJson("""{"title":"x","kind":"sequence","args":{}}"""),
            planJson("""{"title":"x","kind":"open_app","args":{}}"""),
            planJson("""{"title":"x","kind":"tap_element","args":{}}"""))) {
            try {
                TaskPlan.parsePlan(bad)
                fail("should reject: $bad")
            } catch (e: TaskPlan.PlanError) { /* expected */ }
        }
    }

    @Test fun rejectsOversizedPlanAndSecretTyping() {
        val many = (1..13).joinToString(",") {
            """{"title":"s$it","kind":"wait","args":{"ms":100}}""" }
        try {
            TaskPlan.parsePlan(planJson(many)); fail("oversized")
        } catch (e: TaskPlan.PlanError) { /* expected */ }
        try {
            TaskPlan.parsePlan(planJson(
                """{"title":"type","kind":"type_text","args":{"text":"my otp is 123456"}}"""))
            fail("secret typing")
        } catch (e: TaskPlan.PlanError) { /* expected */ }
    }

    @Test fun riskyDetection() {
        assertTrue(TaskPlan.isRisky("Send photo", "tap_text",
            JSONObject().put("text", "Send"), false))
        assertTrue(TaskPlan.isRisky("Delete chat", "tap_text",
            JSONObject(), false))
        assertTrue(TaskPlan.isRisky("Pay now", "tap_text",
            JSONObject(), true))
        assertFalse(TaskPlan.isRisky("Open WhatsApp", "open_app",
            JSONObject().put("app_name", "WhatsApp"), false))
        val plan = TaskPlan.parsePlan(planJson(
            """{"title":"Send the photo","kind":"tap_text","args":{"text":"Send"}}"""))
        assertTrue(plan.steps[0].risky)
        assertTrue(plan.steps[0].confirmText.isNotEmpty())
    }

    private fun nodes(vararg items: JSONObject): JSONArray =
        JSONArray().also { a -> items.forEach { a.put(it) } }

    private fun node(text: String, cx: Int, cy: Int,
                     clickable: Boolean = true,
                     checked: Boolean = false,
                     checkable: Boolean = false,
                     password: Boolean = false,
                     cls: String = "android.widget.Button") = JSONObject()
        .put("text", text).put("class", cls).put("package", "com.example")
        .put("bounds", JSONObject().put("center_x", cx).put("center_y", cy))
        .put("clickable", clickable).put("editable", false)
        .put("checkable", checkable).put("checked", checked)
        .put("scrollable", false).put("enabled", true)
        .put("password", password).put("view_id", "")

    @Test fun elementIndexExcludesPasswordAndDuplicates() {
        val els = TaskPlan.elementIndex(nodes(
            node("Send", 100, 200),
            node("Send", 100, 200),
            node("secret", 50, 50, password = true),
            node("", 10, 10, clickable = false),
            node("Battery percentage", 300, 400,
                checkable = true, checked = true,
                cls = "android.widget.Switch")))
        assertEquals(2, els.size)
        assertEquals("button", els[0].role)
        assertEquals("switch", els[1].role)
        assertTrue(els[1].checked)
    }

    @Test fun resolveElementByLabelAndStaleIndex() {
        val els = TaskPlan.elementIndex(nodes(
            node("Gallery", 100, 100), node("Send", 900, 2000)))
        assertEquals("Send",
            TaskPlan.resolveElement(els, null, "Send", "button")?.label)
        // Stale index whose label no longer matches falls back to label.
        assertEquals("Send",
            TaskPlan.resolveElement(els, 0, "Send", "")?.label)
        assertNull(TaskPlan.resolveElement(els, null, "Nonexistent", ""))
        // Ambiguous identical labels: no guess.
        val dup = TaskPlan.elementIndex(nodes(
            node("Aman", 100, 100), node("Aman", 100, 500)))
        assertNull(TaskPlan.resolveElement(dup, null, "Aman", ""))
    }

    @Test fun deterministicVerify() {
        val before = TaskPlan.screenState("com.launcher",
            nodes(node("WhatsApp", 10, 10)))
        val after = TaskPlan.screenState("com.whatsapp",
            nodes(node("Aman", 10, 10), node("Type a message", 10, 900)))
        assertEquals(TaskPlan.Verdict.PASS, TaskPlan.verify(
            TaskPlan.Expect(packageContains = "whatsapp"), before, after, true))
        assertEquals(TaskPlan.Verdict.FAIL, TaskPlan.verify(
            TaskPlan.Expect(packageContains = "telegram"), before, after, true))
        assertEquals(TaskPlan.Verdict.PASS, TaskPlan.verify(
            TaskPlan.Expect(textPresent = "Aman"), before, after, true))
        assertEquals(TaskPlan.Verdict.FAIL, TaskPlan.verify(
            TaskPlan.Expect(textAbsent = "Aman"), before, after, true))
        assertEquals(TaskPlan.Verdict.FAIL, TaskPlan.verify(
            TaskPlan.Expect(), before, after, false))
        assertEquals(TaskPlan.Verdict.PASS, TaskPlan.verify(
            TaskPlan.Expect(), before, after, true))
        assertEquals(TaskPlan.Verdict.INCONCLUSIVE, TaskPlan.verify(
            TaskPlan.Expect(), after, after, true))
        val checked = TaskPlan.screenState("com.settings", nodes(
            node("Battery percentage", 10, 10, checkable = true,
                checked = true, cls = "android.widget.Switch")))
        assertEquals(TaskPlan.Verdict.PASS, TaskPlan.verify(
            TaskPlan.Expect(checkedLabel = "Battery percentage"),
            before, checked, true))
    }

    @Test fun recoveryBounds() {
        assertEquals(TaskPlan.Recovery.RETRY_STEP,
            TaskPlan.recovery(0, 0, false, false))
        assertEquals(TaskPlan.Recovery.REPLAN,
            TaskPlan.recovery(1, 0, false, false))
        assertEquals(TaskPlan.Recovery.ASK_USER,
            TaskPlan.recovery(1, 1, false, false))
        assertEquals(TaskPlan.Recovery.STOP,
            TaskPlan.recovery(0, 0, true, false))
        assertEquals(TaskPlan.Recovery.STOP,
            TaskPlan.recovery(0, 0, false, true))
    }

    @Test fun complexDetectionAndPhrases() {
        assertTrue(TaskPlan.isComplexGoal(
            "WhatsApp par Aman ko photo bhejo"))
        assertTrue(TaskPlan.isComplexGoal(
            "Settings me jaake battery percentage on karo"))
        assertTrue(TaskPlan.isComplexGoal(
            "ye video download karke dost ko bhej do"))
        assertFalse(TaskPlan.isComplexGoal("volume kam karo"))
        assertFalse(TaskPlan.isComplexGoal("WhatsApp kholo"))
        assertTrue(TaskPlan.isCancelPhrase("ruk jao"))
        assertTrue(TaskPlan.isRepeatPhrase("phir se wahi karo"))
        assertEquals(true, TaskPlan.confirmAnswer("haan"))
        assertEquals(false, TaskPlan.confirmAnswer("nahi"))
        assertNull(TaskPlan.confirmAnswer("kya hua"))
    }

    @Test fun dispatchForSteps() {
        val els = TaskPlan.elementIndex(nodes(node("Send", 900, 2000)))
        val tap = TaskPlan.Step("Send", "tap_element",
            JSONObject().put("label", "Send"), TaskPlan.Expect(),
            true, "Send?")
        val cmd = TaskPlan.dispatchFor(tap, els)
        assertNotNull(cmd)
        assertEquals("tap", cmd!!.optString("action"))
        assertEquals(900, cmd.optInt("x"))
        val missing = TaskPlan.Step("Nope", "tap_element",
            JSONObject().put("label", "Nope"), TaskPlan.Expect(),
            false, "")
        assertNull(TaskPlan.dispatchFor(missing, els))
    }

    @Test fun plannerResponseParsing() {
        val body = JSONObject().put("candidates", JSONArray().put(
            JSONObject().put("content", JSONObject().put("parts",
                JSONArray().put(JSONObject().put("text",
                    """{"summary":"x","steps":[]}""")))))).toString()
        assertTrue(TaskPlan.responseText(body).contains("summary"))
        try {
            TaskPlan.responseText("{}"); fail("empty response")
        } catch (e: TaskPlan.PlanError) { /* expected */ }
        assertEquals(true, TaskPlan.verifyVerdict(
            """{"verdict":"pass","reason":"ok"}"""))
        assertEquals(false, TaskPlan.verifyVerdict(
            """{"verdict":"fail"}"""))
        assertNull(TaskPlan.verifyVerdict("maybe"))
    }

    @Test fun plannerPromptContainsElementsAndRules() {
        val screen = TaskPlan.screenState("com.whatsapp",
            nodes(node("Aman", 100, 200)))
        val prompt = TaskPlan.plannerPrompt(
            "WhatsApp par Aman ko photo bhejo", screen,
            listOf("com.whatsapp: Send -> use bottom right"))
        assertTrue(prompt.contains("[0]"))
        assertTrue(prompt.contains("Aman"))
        assertTrue(prompt.contains("Learned corrections"))
        assertTrue(prompt.contains("risky"))
    }
}

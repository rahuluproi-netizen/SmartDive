package inc.`fun`.joyride

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageDetectorTest {
    @Test fun englishDetected() {
        assertEquals(Lang.ENGLISH,
            LanguageDetector.detect("Open Chrome and search for flights"))
        assertEquals(Lang.ENGLISH,
            LanguageDetector.detect("What is the battery level?"))
        assertEquals(Lang.ENGLISH,
            LanguageDetector.detect("Please send the report tomorrow"))
    }

    @Test fun hinglishDetected() {
        assertEquals(Lang.HINGLISH,
            LanguageDetector.detect("Chrome kholo aur volume badhao"))
        assertEquals(Lang.HINGLISH,
            LanguageDetector.detect("Gemini se baat karo"))
        assertEquals(Lang.HINGLISH,
            LanguageDetector.detect("Battery kitni hai bhai"))
        assertEquals(Lang.HINGLISH,
            LanguageDetector.detect("Ye wala kaam abhi kar do"))
        assertEquals(Lang.HINGLISH,
            LanguageDetector.detect("क्रोम खोलो"))
    }

    @Test fun bhojpuriDetected() {
        assertEquals(Lang.BHOJPURI,
            LanguageDetector.detect("Kaise ba bhai, ka haal ba"))
        assertEquals(Lang.BHOJPURI,
            LanguageDetector.detect("Tohara phone kahan ba"))
        assertEquals(Lang.BHOJPURI,
            LanguageDetector.detect("Hamra kaam ho jai ka"))
        assertEquals(Lang.BHOJPURI,
            LanguageDetector.detect("Raua kaha bani, batawa"))
        assertEquals(Lang.BHOJPURI,
            LanguageDetector.detect("Thik ba, kar di"))
        assertEquals(Lang.BHOJPURI,
            LanguageDetector.detect("कइसे बा, ठीक बा"))
    }

    @Test fun overridePhrases() {
        assertEquals(Lang.BHOJPURI,
            LanguageDetector.overrideFrom("Bhojpuri me bolo"))
        assertEquals(Lang.ENGLISH,
            LanguageDetector.overrideFrom("Speak in English"))
        assertEquals(Lang.HINGLISH,
            LanguageDetector.overrideFrom("Hinglish me baat karo"))
        assertNull(LanguageDetector.overrideFrom("Chrome kholo"))
    }

    @Test fun overrideWinsOverDetection() {
        assertEquals(Lang.BHOJPURI,
            LanguageDetector.resolve("Open Chrome", Lang.BHOJPURI))
        assertEquals(Lang.ENGLISH,
            LanguageDetector.resolve("Open Chrome", null))
    }
}

class TeachTest {
    @Test fun teachRequestAndGuide() {
        assertTrue(Teach.isTeachRequest("Sikhao, Gemini Live kaise start karu"))
        assertTrue(Teach.isTeachRequest("Teach me how to use permissions"))
        assertFalse(Teach.isTeachRequest("Chrome kholo"))
        val guide = Teach.find("permissions kaise on karu")
        assertNotNull(guide)
        assertEquals("permissions", guide!!.topic)
        assertTrue(Teach.render(guide, Lang.HINGLISH).contains("1."))
        assertTrue(Teach.render(guide, Lang.BHOJPURI).isNotEmpty())
        assertNull(Teach.find("quantum physics"))
    }
}

class LearnerTest {
    private fun record(action: String = "click_text",
                       intended: String = "Send", ok: Boolean = true,
                       wrong: Boolean = false, latency: Long = 100,
                       error: String = "") = Learner.Record(
        at = 1, action = action, intended = intended, actual = "",
        app = "com.example", ok = ok, wrong = wrong, latencyMs = latency,
        errorType = error, generation = 1)

    @Test fun mismatchDetection() {
        val okResult = JSONObject().put("ok", true).put("text", "Send")
        assertFalse(Learner.isMismatch("click_text", "Send", okResult, "", ""))
        val wrongText = JSONObject().put("ok", true).put("text", "Delete")
        assertTrue(Learner.isMismatch("click_text", "Send", wrongText, "", ""))
        val failed = JSONObject().put("ok", false)
        assertTrue(Learner.isMismatch("tap", "10,10", failed, "", ""))
        assertTrue(Learner.isMismatch("open_app", "Chrome", okResult,
            "com.android.chrome", "com.other"))
        assertFalse(Learner.isMismatch("open_app", "Chrome", okResult,
            "com.android.chrome", "com.android.chrome"))
    }

    @Test fun correctionPhraseAndRule() {
        assertTrue(Learner.isCorrectionPhrase("galat tap ho gaya"))
        assertTrue(Learner.isCorrectionPhrase("wahan nahi, yahan"))
        assertFalse(Learner.isCorrectionPhrase("Chrome kholo"))
        val rule = Learner.ruleFromCorrection("r1",
            record(intended = "Settings"), "App settings", 0, 0, 5)
        assertNotNull(rule)
        assertEquals("App settings", rule!!.preferredText)
        // Destructive actions are never learned from.
        assertNull(Learner.ruleFromCorrection("r2",
            record(action = "click_text", intended = "Delete"),
            "Delete", 0, 0, 5))
        assertTrue(Learner.isDestructive("click_text", "Pay now"))
        assertFalse(Learner.isDestructive("click_text", "Settings"))
    }

    @Test fun ruleLookupRespectsEnabledAndApp() {
        val rule = Learner.Rule("r1", "com.example", "Settings",
            "App settings", 0, 0, true, 1, "user_correction")
        assertNotNull(Learner.findRule(listOf(rule), "com.example", "settings"))
        assertNull(Learner.findRule(listOf(rule), "com.other", "Settings"))
        assertNull(Learner.findRule(
            listOf(rule.copy(enabled = false)), "com.example", "Settings"))
    }

    @Test fun statsComputed() {
        val records = listOf(
            record(ok = true, latency = 100),
            record(ok = true, wrong = true, latency = 300),
            record(ok = false, latency = 200, error = "stale_generation"),
            record(ok = false, latency = 400, error = "stale_generation"),
        )
        val stats = Learner.stats(records)
        assertEquals(4, stats.total)
        assertEquals(0.25, stats.successRate, 0.001)
        assertEquals(0.25, stats.wrongRate, 0.001)
        assertEquals(250, stats.avgLatencyMs)
        assertEquals(2, stats.failuresByType["stale_generation"])
        assertEquals(1.0, Learner.stats(emptyList()).successRate, 0.001)
    }

    @Test fun recordJsonRoundTrip() {
        val r = record(wrong = true, error = "x")
        val back = Learner.Record.fromJson(r.toJson())
        assertEquals(r.action, back.action)
        assertEquals(r.intended, back.intended)
        assertTrue(back.wrong)
    }
}

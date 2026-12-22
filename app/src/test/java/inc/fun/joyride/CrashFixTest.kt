package inc.`fun`.joyride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashFixTest {
    @Test fun springSurvivesExtremeInputs() {
        val s = Spring(Float.NaN, 100f, Float.POSITIVE_INFINITY)
        assertEquals(100f, s.step(Float.NaN), 0.001f)
        assertTrue(s.settled)
        val huge = Spring(0f, 100f, 1e30f)
        repeat(5000) { huge.step(0.016f) }
        assertTrue(huge.value.isFinite())
        assertEquals(100f, huge.value, 0.01f)
        val zeroDt = Spring(0f, 50f)
        repeat(5000) { zeroDt.step(0f) }
        assertEquals(50f, zeroDt.value, 0.01f)
        val neg = Spring(0f, 10f)
        neg.retarget(Float.NaN)
        assertEquals(10f, neg.target, 0.001f)
    }

    @Test fun openingSequenceAlwaysTerminates() {
        assertEquals(OpeningTimeline.Phase.DONE,
            OpeningTimeline.phaseAt(Long.MAX_VALUE / 2, false))
        assertEquals(OpeningTimeline.Phase.DONE,
            OpeningTimeline.phaseAt(-1000, true))
        assertTrue(OpeningTimeline.squashAt(Long.MAX_VALUE / 2).isFinite())
    }

    @Test fun crashRecordFormatParseDisplay() {
        val e = IllegalStateException("boom token=abcdefghijklmnopqrstuvwxyz0123456789")
        val text = CrashCapture.format(e, "0.8.0-public", 123456789L)
        val parsed = CrashCapture.parse(text)!!
        assertEquals("java.lang.IllegalStateException",
            parsed.optString("type"))
        assertEquals("0.8.0-public", parsed.optString("version"))
        assertFalse(text.contains("abcdefghijklmnopqrstuvwxyz0123456789"))
        assertTrue(CrashCapture.display(text).contains("IllegalStateException"))
        assertEquals(null, CrashCapture.parse("not json"))
    }
}

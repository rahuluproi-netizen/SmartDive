package inc.`fun`.joyride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionLimitTest {
    @Test fun sessionCapIsSixtyMinutes() {
        assertEquals(60L * 60 * 1000, ClaudeForeground.SESSION_MS)
    }

    @Test fun defaultGeminiModelIsLive1() {
        assertEquals("gemini-live-1", GeminiProtocol.DEFAULT_MODEL)
        assertEquals("gemini-live-1", GeminiProtocol.MODELS.first())
        assertTrue(GeminiProtocol.MODELS.contains("gemini-4-live"))
    }
}

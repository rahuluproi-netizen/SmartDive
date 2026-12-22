package inc.`fun`.joyride

import org.junit.Assert.*
import org.junit.Test

class LogicTest {
    @Test fun devanagariNormalizesToRomanHinglish() {
        assertEquals("whatsapp kholo", Logic.normalizeVoice("व्हाट्सएप खोलो"))
        assertEquals("settings kholo", Logic.normalizeVoice("सेटिंग्स खोलो"))
        assertEquals("battery kitni hai", Logic.normalizeVoice("बैटरी कितनी है"))
    }

    @Test fun voiceParserLocalCommands() {
        val open = Logic.parseVoice("व्हाट्सएप खोलो")
        assertTrue(open is Logic.VoiceIntent.Command)
        assertEquals("open_app",
            (open as Logic.VoiceIntent.Command).command.getString("action"))
        assertEquals("WhatsApp", open.command.getString("app_name"))

        val scroll = Logic.parseVoice("neeche scroll karo")
        assertTrue(scroll is Logic.VoiceIntent.Command)
        assertEquals("down",
            (scroll as Logic.VoiceIntent.Command).command.getString("direction"))

        val back = Logic.parseVoice("peeche jao")
        assertEquals("back",
            (back as Logic.VoiceIntent.Command).command.getString("action"))

        assertTrue(Logic.parseVoice("battery kitni hai")
            is Logic.VoiceIntent.Battery)
    }

    @Test fun voiceParserComplexIsHonestUnknown() {
        val intent = Logic.parseVoice("meri photo ko cartoon bana kar dost ko bhej do")
        assertTrue(intent is Logic.VoiceIntent.Unknown)
        assertTrue((intent as Logic.VoiceIntent.Unknown).reply
            .contains("Gemini Live"))
    }

    @Test fun secretRejection() {
        assertTrue(Logic.containsSecret("mera password hunter2 hai"))
        assertTrue(Logic.containsSecret("OTP 123456"))
        assertTrue(Logic.containsSecret("api key abc"))
        assertFalse(Logic.containsSecret("WhatsApp ka search upar hai"))
    }

    @Test fun staleGeneration() {
        assertTrue(Logic.isStale(3, 4))
        assertFalse(Logic.isStale(4, 4))
        assertFalse(Logic.isStale(null, 4))
    }

    @Test fun frameRingBufferChangeDetectionAndEviction() {
        val ring = FrameRingBuffer<String>(3)
        assertTrue(ring.add("a", 1, 1, 10).changed)
        assertFalse(ring.add("b", 2, 1, 10).changed)
        assertTrue(ring.add("c", 3, 2, 11).changed)
        ring.add("d", 4, 2, 11)
        assertEquals(3, ring.size())
        assertEquals("d", ring.latest()?.value)
        assertEquals(4, ring.totalFrames)
        assertEquals(2, ring.changedFrames)
    }

    @Test fun sampleHashStableAndSensitive() {
        val a = ByteArray(1000) { (it % 251).toByte() }
        val b = a.copyOf().also { it[500] = 99 }
        assertEquals(FrameRingBuffer.sampleHash(a), FrameRingBuffer.sampleHash(a.copyOf()))
        assertNotEquals(FrameRingBuffer.sampleHash(a), FrameRingBuffer.sampleHash(b))
    }
}

package inc.`fun`.joyride

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import javax.crypto.KeyGenerator

class GeminiProtocolTest {

    @Test fun setupMessageShape() {
        val msg = GeminiProtocol.setupMessage("gemini-4-live", null)
        val setup = msg.getJSONObject("setup")
        assertEquals("models/gemini-4-live", setup.getString("model"))
        assertEquals("AUDIO", setup.getJSONObject("generationConfig")
            .getJSONArray("responseModalities").getString(0))
        assertTrue(setup.getJSONObject("systemInstruction")
            .getJSONArray("parts").getJSONObject(0)
            .getString("text").contains("Smart Dive"))
        assertTrue(setup.has("inputAudioTranscription"))
        assertTrue(setup.has("outputAudioTranscription"))
        assertTrue(setup.getJSONObject("contextWindowCompression")
            .has("slidingWindow"))
        assertFalse(setup.getJSONObject("realtimeInputConfig")
            .getJSONObject("automaticActivityDetection")
            .getBoolean("disabled"))
        // No handle on a fresh session.
        assertFalse(setup.getJSONObject("sessionResumption").has("handle"))
        val tools = setup.getJSONArray("tools").getJSONObject(0)
            .getJSONArray("functionDeclarations")
        assertEquals(GeminiProtocol.TOOL_NAMES.size, tools.length())
    }

    @Test fun setupResumptionHandleAndModelPrefix() {
        val setup = GeminiProtocol
            .setupMessage("models/gemini-live-1", "handle-123")
            .getJSONObject("setup")
        assertEquals("models/gemini-live-1", setup.getString("model"))
        assertEquals("handle-123", setup.getJSONObject("sessionResumption")
            .getString("handle"))
    }

    @Test fun toolDeclarationsMatchToolNames() {
        val tools = GeminiProtocol.toolDeclarations()
        val names = (0 until tools.length()).map {
            tools.getJSONObject(it).getString("name")
        }.toSet()
        assertEquals(GeminiProtocol.TOOL_NAMES, names)
        for (i in 0 until tools.length()) {
            val decl = tools.getJSONObject(i)
            assertTrue(decl.getString("description").isNotBlank())
            assertEquals("OBJECT", decl.getJSONObject("parameters")
                .getString("type"))
        }
    }

    @Test fun toolCallConvertsToDispatchCommands() {
        fun cmd(name: String, args: JSONObject) =
            GeminiProtocol.commandForTool(name, args)!!

        assertEquals("open_app", cmd("open_app",
            JSONObject().put("app_name", "WhatsApp")).getString("action"))
        assertEquals("WhatsApp", cmd("open_app",
            JSONObject().put("app_name", "WhatsApp")).getString("app_name"))
        assertEquals("observe", cmd("observe_screen", JSONObject())
            .getString("action"))
        val tap = cmd("tap", JSONObject().put("x", 100).put("y", 200))
        assertEquals(100L, tap.getLong("x"))
        assertEquals(200L, tap.getLong("y"))
        assertEquals("up", cmd("scroll",
            JSONObject().put("direction", "up")).getString("direction"))
        // Anything that is not "up" safely becomes "down".
        assertEquals("down", cmd("scroll",
            JSONObject().put("direction", "sideways")).getString("direction"))
        assertEquals(10_000L, cmd("wait",
            JSONObject().put("ms", 999_999)).getLong("ms"))
        // No supervisor tool in the public build.
        assertNull(GeminiProtocol.commandForTool("ask_" + "muse",
            JSONObject().put("task", "report banao")))
        assertNull(GeminiProtocol.commandForTool("delete_everything",
            JSONObject()))
        // Null args must not crash.
        assertEquals("observe",
            GeminiProtocol.commandForTool("observe_screen", null)!!
                .getString("action"))
    }

    @Test fun audioAndVideoEnvelopes() {
        val pcm = ByteArray(GeminiProtocol.MIC_CHUNK_BYTES) { it.toByte() }
        val audio = GeminiProtocol.audioMessage(pcm, pcm.size)
            .getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", audio.getString("mimeType"))
        assertArrayEquals(pcm,
            Base64.getDecoder().decode(audio.getString("data")))
        // Partial chunk honours length.
        val partial = GeminiProtocol.audioMessage(pcm, 100)
            .getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals(100,
            Base64.getDecoder().decode(partial.getString("data")).size)
        // 80 ms chunk sizing at 16 kHz PCM16.
        assertEquals(2560, GeminiProtocol.MIC_CHUNK_BYTES)

        val jpeg = byteArrayOf(1, 2, 3, 4)
        val video = GeminiProtocol.videoMessage(jpeg)
            .getJSONObject("realtimeInput").getJSONObject("video")
        assertEquals("image/jpeg", video.getString("mimeType"))
        assertArrayEquals(jpeg,
            Base64.getDecoder().decode(video.getString("data")))
    }

    @Test fun toolResponseEnvelope() {
        val msg = GeminiProtocol.toolResponseMessage(listOf(
            Triple("call-1", "open_app",
                JSONObject().put("ok", true))))
        val responses = msg.getJSONObject("toolResponse")
            .getJSONArray("functionResponses")
        assertEquals(1, responses.length())
        assertEquals("call-1", responses.getJSONObject(0).getString("id"))
        assertEquals("open_app", responses.getJSONObject(0).getString("name"))
        assertTrue(responses.getJSONObject(0).getJSONObject("response")
            .getJSONObject("result").getBoolean("ok"))
    }

    @Test fun sanitizeStripsImagesAndTruncates() {
        val result = JSONObject()
            .put("ok", true)
            .put("image_base64", "AAAA".repeat(5000))
            .put("screen", JSONObject()
                .put("screen", "x".repeat(9000))
                .put("screenshot", JSONObject()
                    .put("image_base64", "BBBB")))
        val clean = GeminiProtocol.sanitizeResult(result)
        assertFalse(clean.has("image_base64"))
        assertTrue(clean.has("image_note"))
        assertFalse(clean.getJSONObject("screen").getJSONObject("screenshot")
            .has("image_base64"))
        assertTrue(clean.getJSONObject("screen").getString("screen").length
            <= 6015)
        // Original result is untouched.
        assertTrue(result.has("image_base64"))
    }

    @Test fun errorClassification() {
        assertEquals(GeminiProtocol.ErrorKind.AUTH,
            GeminiProtocol.classifyError(403, "forbidden"))
        assertEquals(GeminiProtocol.ErrorKind.AUTH,
            GeminiProtocol.classifyError(400, "API key not valid"))
        assertEquals(GeminiProtocol.ErrorKind.QUOTA,
            GeminiProtocol.classifyError(429, ""))
        assertEquals(GeminiProtocol.ErrorKind.QUOTA,
            GeminiProtocol.classifyError(null, "RESOURCE_EXHAUSTED quota"))
        assertEquals(GeminiProtocol.ErrorKind.NETWORK,
            GeminiProtocol.classifyError(503, ""))
        assertEquals(GeminiProtocol.ErrorKind.NETWORK,
            GeminiProtocol.classifyError(null, "connection reset"))
        assertEquals(GeminiProtocol.ErrorKind.PROTOCOL,
            GeminiProtocol.classifyError(null, "model not found"))
        assertFalse(GeminiProtocol.shouldReconnect(
            GeminiProtocol.ErrorKind.AUTH))
        assertFalse(GeminiProtocol.shouldReconnect(
            GeminiProtocol.ErrorKind.QUOTA))
        assertTrue(GeminiProtocol.shouldReconnect(
            GeminiProtocol.ErrorKind.NETWORK))
    }

    @Test fun frameThrottleOneFpsChangedOnly() {
        val throttle = GeminiProtocol.FrameThrottle()
        assertTrue(throttle.shouldSend(10_000, 9_900, changed = true))
        // Too soon (<1s) even though newer + changed.
        assertFalse(throttle.shouldSend(10_500, 10_400, changed = true))
        // Unchanged frame never sends.
        assertFalse(throttle.shouldSend(11_500, 11_400, changed = false))
        // Same/older frame never resends.
        assertFalse(throttle.shouldSend(11_500, 9_900, changed = true))
        assertTrue(throttle.shouldSend(11_500, 11_450, changed = true))
        throttle.reset()
        assertTrue(throttle.shouldSend(11_600, 11_550, changed = true))
    }

    @Test fun keyCryptoRoundTripAndTamper() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }
            .generateKey()
        val packed = GeminiProtocol.KeyCrypto.encrypt(key, "test-key-1234567890")
        assertFalse(packed.contains("test-key"))
        assertEquals("test-key-1234567890",
            GeminiProtocol.KeyCrypto.decrypt(key, packed))
        // Wrong key / tampered payload / garbage all fail closed.
        val other = KeyGenerator.getInstance("AES").apply { init(256) }
            .generateKey()
        assertNull(GeminiProtocol.KeyCrypto.decrypt(other, packed))
        assertNull(GeminiProtocol.KeyCrypto.decrypt(key, packed + "x"))
        assertNull(GeminiProtocol.KeyCrypto.decrypt(key, "not-packed"))
        assertNull(GeminiProtocol.KeyCrypto.decrypt(key, ""))
    }

    @Test fun keyShapeCheck() {
        assertTrue(GeminiProtocol.KeyCrypto
            .looksLikeKey("AI" + "za" + "TestKeyForShapeCheckOnly1234567890"))
        assertFalse(GeminiProtocol.KeyCrypto.looksLikeKey("short"))
        assertFalse(GeminiProtocol.KeyCrypto
            .looksLikeKey("has spaces in the key value here"))
        assertFalse(GeminiProtocol.KeyCrypto.looksLikeKey(""))
    }
}

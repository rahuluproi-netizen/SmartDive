package inc.`fun`.joyride

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** v0.4.1: broad Hinglish/English/Devanagari local command coverage. */
class VoiceParserTest {
    private fun command(raw: String): JSONObject {
        val intent = Logic.parseVoice(raw)
        assertTrue("$raw -> $intent", intent is Logic.VoiceIntent.Command)
        return (intent as Logic.VoiceIntent.Command).command
    }

    private fun action(raw: String) = command(raw).getString("action")

    @Test fun homeVariants() {
        assertEquals("home", action("गो टू होम"))
        assertEquals("home", action("go home"))
        assertEquals("home", action("home jao"))
        assertEquals("home", action("home screen par jao"))
    }

    @Test fun notificationCenter() {
        assertEquals("notifications", action("ओपन नोटिफिकेशन सेंटर"))
        assertEquals("notifications", action("notification center kholo"))
        assertEquals("notifications", action("notifications kholo"))
        assertEquals("quick_settings", action("quick settings kholo"))
    }

    @Test fun navigationGlobals() {
        assertEquals("back", action("go back"))
        assertEquals("back", action("peeche jao"))
        assertEquals("recents", action("recent apps kholo"))
        assertEquals("split_screen", action("split screen karo"))
        assertEquals("lock_screen", action("phone lock karo"))
        assertEquals("system_screenshot", action("screenshot lo"))
        assertEquals("close_app", action("app band karo"))
    }

    @Test fun openAnyApp() {
        assertEquals("Chrome", command("कैन यू ओपन क्रोम").getString("app_name"))
        assertEquals("WhatsApp", command("whatsapp kholo").getString("app_name"))
        assertEquals("Spotify", command("open spotify").getString("app_name"))
        assertEquals("Zomato", command("zomato chalao").getString("app_name"))
        assertEquals("Gallery", command("photos kholo").getString("app_name"))
        assertEquals("Camera", command("camera kholo").getString("app_name"))
        // Unknown app names still route to open_app by name.
        assertEquals("open_app", action("open myfitnesspal"))
        assertEquals("Myfitnesspal",
            command("open myfitnesspal").getString("app_name"))
    }

    @Test fun volumeAndTorch() {
        assertEquals("up", command("volume badhao").getString("direction"))
        assertEquals("down", command("awaaz kam karo").getString("direction"))
        assertEquals("mute", command("phone silent karo").getString("direction"))
        assertEquals("unmute", command("volume unmute karo").getString("direction"))
        assertEquals(50, command("volume 50 percent karo").getInt("level"))
        assertTrue(command("torch on karo").getBoolean("on"))
        assertFalse(command("flashlight band karo").getBoolean("on"))
        assertEquals("flashlight", action("टॉर्च चालू करो"))
    }

    @Test fun settingsSections() {
        assertEquals("wifi", command("wifi kholo").getString("section"))
        // On/off toggles are QS tiles, not Settings trips.
        assertEquals("qs_tile", action("wifi on karo"))
        assertEquals("wifi", command("wifi settings kholo").getString("section"))
        assertEquals("bluetooth",
            command("bluetooth settings kholo").getString("section"))
        assertEquals("qs_tile", action("airplane mode on karo"))
        assertEquals("airplane",
            command("airplane settings kholo").getString("section"))
        assertEquals("display",
            command("brightness badhao settings").getString("section"))
        assertEquals("open_settings", action("hotspot kholo"))
        assertEquals("Settings", command("settings kholo").getString("app_name"))
    }

    @Test fun scrollDirections() {
        assertEquals("down", command("neeche scroll karo").getString("direction"))
        assertEquals("up", command("upar scroll karo").getString("direction"))
        assertEquals("left", command("left swipe karo").getString("direction"))
        assertEquals("right", command("right swipe karo").getString("direction"))
    }

    @Test fun typeSearchClick() {
        assertEquals("hello bhai",
            command("likho hello bhai").getString("text"))
        assertEquals("type_text", action("hello world likho"))
        assertEquals("cricket score",
            command("search karo cricket score").getString("query"))
        assertEquals("cricket score",
            command("cricket score search karo").getString("query"))
        assertEquals("search", action("google par mausam dhoondho"))
        assertEquals("send", command("send par click karo").getString("text"))
        assertEquals("click_text", action("ok dabao"))
        assertEquals("press_enter", action("enter dabao"))
        assertEquals("backspace", command("mitao").getString("key"))
    }

    @Test fun sessionControl() {
        assertEquals("pause", action("ruko"))
        assertEquals("pause", action("pause karo"))
        assertEquals("resume", action("resume karo"))
        assertEquals("stop_session", action("session band karo"))
        assertEquals("mute", action("mic mute karo"))
        assertEquals("unmute", action("mic unmute karo"))
        assertEquals("live_screen_off", action("live screen band karo"))
        assertEquals("gemini_start", action("gemini live start karo"))
        assertTrue(Logic.parseVoice("live screen on karo")
            is Logic.VoiceIntent.Reply)
    }

    @Test fun spokenAnswers() {
        assertTrue(Logic.parseVoice("battery kitni hai")
            is Logic.VoiceIntent.Battery)
        assertTrue(Logic.parseVoice("kitne baje hain") is Logic.VoiceIntent.Time)
        assertTrue(Logic.parseVoice("aaj kya date hai") is Logic.VoiceIntent.Date)
        assertTrue(Logic.parseVoice("phir bolo") is Logic.VoiceIntent.Repeat)
        val help = Logic.parseVoice("kya kya kar sakte ho")
        assertTrue(help is Logic.VoiceIntent.Reply)
        assertTrue((help as Logic.VoiceIntent.Reply).reply.contains("Gemini Live"))
    }

    @Test fun callsAndMessagesAreNotAutoSent() {
        for (raw in listOf("mummy ko call karo", "whatsapp par dost ko hello bhejo",
            "dost ko message bhejo")) {
            val intent = Logic.parseVoice(raw)
            assertTrue("$raw -> $intent", intent is Logic.VoiceIntent.Unknown)
            assertTrue((intent as Logic.VoiceIntent.Unknown).reply
                .contains("confirm"))
        }
    }

    @Test fun unknownIsHonestFailure() {
        val intent = Logic.parseVoice("meri photo ko cartoon bana do")
        assertTrue(intent is Logic.VoiceIntent.Unknown)
        val unknown = intent as Logic.VoiceIntent.Unknown
        assertTrue(unknown.reply.contains("nahi kar paya"))
        assertTrue(unknown.replyEn.contains("could not"))
        assertFalse(unknown.reply.contains("bhej diya"))
    }
}

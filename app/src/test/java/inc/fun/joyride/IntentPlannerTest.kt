package inc.`fun`.joyride

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Deterministic intent planner: shade/QS system controls must
 * never fall into Settings, and explicit Settings asks still do.
 */
class IntentPlannerTest {
    private fun command(raw: String): JSONObject {
        val intent = Logic.parseVoice(raw)
        assertTrue("$raw -> $intent", intent is Logic.VoiceIntent.Command)
        return (intent as Logic.VoiceIntent.Command).command
    }

    private fun action(raw: String) = command(raw).getString("action")

    private fun assertVolume(raw: String, direction: String, via: String,
                             explicit: Boolean, steps: Int? = null) {
        val c = command(raw)
        assertEquals("$raw action", "volume", c.getString("action"))
        assertEquals("$raw direction", direction, c.getString("direction"))
        assertEquals("$raw via", via, c.getString("via"))
        assertEquals("$raw explicit_panel", explicit,
            c.getBoolean("explicit_panel"))
        if (steps != null) assertEquals("$raw steps", steps, c.getInt("steps"))
    }

    private fun assertTile(raw: String, tile: String, state: String) {
        val c = command(raw)
        assertEquals("$raw action", "qs_tile", c.getString("action"))
        assertEquals("$raw tile", tile, c.getString("tile"))
        assertEquals("$raw state", state, c.getString("state"))
    }

    @Test fun volumeBasicsAndSpellings() {
        assertVolume("Volume kam kar", "down", "auto", false)
        assertVolume("volume badhao", "up", "auto", false)
        assertVolume("Volume thoda zyada kar de", "up", "auto", false, 1)
        assertVolume("volume thoda zyaada kar", "up", "auto", false, 1)
        assertVolume("volume jyada kar do", "up", "auto", false)
        assertVolume("volume jyaada karo", "up", "auto", false)
        assertVolume("awaaz badhayo", "up", "auto", false)
        assertVolume("awaaz ghatao", "down", "auto", false)
        assertVolume("volume thoda kam", "down", "auto", false, 1)
        assertVolume("volume bahut zyada kar do", "up", "auto", false, 3)
        assertVolume("volume zor se badhao", "up", "auto", false, 3)
        assertVolume("volume 2 step badhao", "up", "auto", false, 2)
        assertVolume("volume up karo", "up", "auto", false)
        assertVolume("volume down karo", "down", "auto", false)
        // Last direction marker wins over a state description.
        assertVolume("volume bahut zyada hai thoda kam kar", "down", "auto",
            false, 1)
        assertVolume("volume kam hai zyada kar do", "up", "auto", false)
    }

    @Test fun volumeLevelsMuteUnmute() {
        assertEquals(50, command("volume 50 percent").getInt("level"))
        assertEquals(50, command("volume 50 percent karo").getInt("level"))
        assertEquals(30, command("volume 30% kar do").getInt("level"))
        assertEquals(50, command("volume aadha kar").getInt("level"))
        assertEquals(100, command("volume full kar do").getInt("level"))
        assertEquals(100, command("volume max karo").getInt("level"))
        assertEquals(10, command("volume bilkul kam kar").getInt("level"))
        assertEquals(10, command("volume min karo").getInt("level"))
        assertVolume("volume band kar", "mute", "auto", false)
        assertVolume("phone silent karo", "mute", "auto", false)
        assertVolume("mute karo", "mute", "auto", false)
        assertVolume("volume unmute karo", "unmute", "auto", false)
        assertVolume("silent hatao", "unmute", "auto", false)
        assertVolume("silent mode off karo", "unmute", "auto", false)
        assertEquals("auto", command("volume 50 percent").getString("via"))
        assertFalse(command("volume 50 percent").getBoolean("explicit_panel"))
    }

    @Test fun volumeViaShadePanel() {
        // The original failure: slider/panel phrases went to Settings.
        assertVolume("volume slider dekh ke volume kam kar", "down",
            "shade", true)
        assertVolume("volume slider dekh ke volume zyaada kar", "up",
            "shade", true)
        assertVolume("Quick settings wali volume slider use kar ke volume " +
            "kam karo", "down", "shade", true)
        assertVolume("upar wale panel se volume kam kar", "down",
            "shade", true)
        assertVolume("settings me mat jaana, upar wala panel use karke " +
            "volume kam kar", "down", "shade", true)
        assertVolume("settings mat kholo volume badhao", "up", "shade", true)
        // Panel mention alone (no volume verb) opens quick settings.
        assertEquals("quick_settings",
            action("Settings me mat jaana, upar wala panel use kar"))
        assertEquals("quick_settings", action("quick settings kholo"))
        assertEquals("quick_settings", action("volume slider dikhao"))
    }

    @Test fun brightnessIntents() {
        val half = command("Brightness aadhi kar")
        assertEquals("brightness", half.getString("action"))
        assertEquals(50, half.getInt("level"))
        assertEquals("auto", half.getString("via"))
        assertFalse(half.getBoolean("explicit_panel"))
        assertEquals("down",
            command("brightness kam karo").getString("direction"))
        assertEquals("up",
            command("brightness zyada kar do").getString("direction"))
        assertEquals("up",
            command("brightness thodi zyaada kar").getString("direction"))
        assertEquals(30, command("brightness 30 percent").getInt("level"))
        assertEquals(100, command("brightness full karo").getInt("level"))
        assertEquals(10, command("brightness bilkul kam kar").getInt("level"))
        val shade = command("quick settings wali brightness slider se " +
            "brightness kam karo")
        assertEquals("brightness", shade.getString("action"))
        assertEquals("down", shade.getString("direction"))
        assertEquals("shade", shade.getString("via"))
        assertTrue(shade.getBoolean("explicit_panel"))
        assertEquals("down",
            command("screen ki roshni kam kar").getString("direction"))
    }

    @Test fun qsTilesNeverOpenSettings() {
        assertTile("Wi-Fi on kar", "wifi", "on")
        assertTile("wifi band kar do", "wifi", "off")
        assertTile("wifi on karo", "wifi", "on")
        assertTile("wifi toggle karo", "wifi", "toggle")
        assertTile("Bluetooth band kar", "bluetooth", "off")
        assertTile("bluetooth on karo", "bluetooth", "on")
        assertTile("airplane mode on karo", "airplane", "on")
        assertTile("flight mode band kar", "airplane", "off")
        assertTile("hotspot on kar do", "hotspot", "on")
        assertTile("hotspot band karo", "hotspot", "off")
        assertTile("mobile data band kar", "mobile_data", "off")
        assertTile("data on karo", "mobile_data", "on")
        assertTile("location on karo", "location", "on")
        assertTile("gps band kar do", "location", "off")
        assertTile("nfc on karo", "nfc", "on")
        assertTile("auto rotate band kar", "rotation", "off")
        assertTile("rotation on karo", "rotation", "on")
        assertTile("dnd on karo", "dnd", "on")
        assertTile("do not disturb band kar", "dnd", "off")
        assertTile("settings me mat jaana wifi on kar", "wifi", "on")
        assertTile("quick settings se bluetooth on kar", "bluetooth", "on")
        // Torch keeps the flashlight action.
        assertEquals("flashlight", action("torch on karo"))
        assertTrue(command("torch on karo").getBoolean("on"))
        assertFalse(command("flashlight band karo").getBoolean("on"))
    }

    @Test fun explicitSettingsStillSettings() {
        assertEquals("Settings",
            command("settings kholo").getString("app_name"))
        assertEquals("wifi",
            command("wifi settings kholo").getString("section"))
        assertEquals("bluetooth",
            command("bluetooth settings kholo").getString("section"))
        assertEquals("display",
            command("brightness settings kholo").getString("section"))
        assertEquals("display",
            command("brightness badhao settings").getString("section"))
        assertEquals("sound",
            command("volume settings kholo").getString("section"))
        assertEquals("wifi", command("wifi kholo").getString("section"))
        assertEquals("open_settings", action("hotspot kholo"))
        assertEquals("notifications",
            command("notification settings kholo").getString("section"))
    }

    @Test fun notificationShadeAndDismiss() {
        assertEquals("notifications",
            action("Upar se notification panel khol"))
        assertEquals("notifications", action("notification panel kholo"))
        assertEquals("notifications", action("notifications kholo"))
        assertEquals("dismiss_notification",
            action("Is notification ko dismiss kar"))
        assertEquals("dismiss_notification",
            action("notification hatao"))
        assertEquals("dismiss_notification",
            action("ye notification band kar do"))
        assertEquals("dismiss_notification",
            action("saari notifications clear kar do"))
        val named = command("whatsapp wali notification dismiss kar")
        assertEquals("dismiss_notification", named.getString("action"))
        assertEquals("whatsapp", named.getString("text"))
        assertFalse(command("is notification ko dismiss kar").has("text"))
    }

    @Test fun shadeSliderDrags() {
        val top = command("Jo slider screen ke upar hai usko left kar")
        assertEquals("shade_slider", top.getString("action"))
        assertEquals("top", top.getString("which"))
        assertEquals("left", top.getString("direction"))
        assertEquals("small", top.getString("amount"))
        val right = command("upar wale slider ko right kar do")
        assertEquals("top", right.getString("which"))
        assertEquals("right", right.getString("direction"))
        val vol = command("volume slider ko right kar")
        assertEquals("shade_slider", vol.getString("action"))
        assertEquals("volume", vol.getString("which"))
        assertEquals("right", vol.getString("direction"))
        val bright = command("brightness slider thoda left karo")
        assertEquals("brightness", bright.getString("which"))
        assertEquals("left", bright.getString("direction"))
        assertEquals("small", bright.getString("amount"))
        assertEquals("half",
            command("slider ko aadha right kar").getString("amount"))
        assertEquals("full",
            command("slider ko poora left kar").getString("amount"))
    }

    @Test fun screenAwareTapAndObserve() {
        val unnamed = Logic.parseVoice("Is button ko tap kar")
        assertTrue(unnamed is Logic.VoiceIntent.Unknown)
        assertTrue((unnamed as Logic.VoiceIntent.Unknown).reply
            .contains("choose nahi kar paya"))
        assertTrue(Logic.parseVoice("ye wala button dabao")
            is Logic.VoiceIntent.Unknown)
        val send = command("Send button tap kar")
        assertEquals("click_text", send.getString("action"))
        assertEquals("send", send.getString("text"))
        assertEquals("x", command("X button ko tap karo").getString("text"))
        assertEquals("login",
            command("login button par click karo").getString("text"))
        assertEquals("observe",
            action("Pehle screen dekh, phir sahi element choose kar"))
        assertEquals("observe", action("screen dekho"))
    }

    @Test fun devanagariSystemControls() {
        assertVolume("वॉल्यूम थोड़ा ज़्यादा कर दो", "up", "auto", false, 1)
        assertVolume("वॉल्यूम स्लाइडर देख के वॉल्यूम कम कर", "down",
            "shade", true)
        assertEquals(50, command("ब्राइटनेस आधी कर दो").getInt("level"))
        assertEquals("dismiss_notification", action("नोटिफिकेशन हटाओ"))
        assertEquals("quick_settings",
            action("सेटिंग्स में मत जाना, ऊपर वाला पैनल इस्तेमाल करो"))
        assertTile("वाईफाई चालू करो", "wifi", "on")
        assertTile("ब्लूटूथ बंद करो", "bluetooth", "off")
        assertEquals("notifications", action("ऊपर से नोटिफिकेशन पैनल खोलो"))
    }

    @Test fun regressions() {
        assertEquals("WhatsApp",
            command("whatsapp kholo").getString("app_name"))
        assertEquals("home", action("home jao"))
        assertEquals("down",
            command("neeche scroll karo").getString("direction"))
        assertEquals("up",
            command("upar scroll karo").getString("direction"))
        assertEquals("send",
            command("send par click karo").getString("text"))
        assertEquals("press_enter", action("enter dabao"))
        assertEquals("hello bhai",
            command("likho hello bhai").getString("text"))
        assertEquals("cricket score",
            command("search karo cricket score").getString("query"))
        assertTrue(Logic.parseVoice("battery kitni hai")
            is Logic.VoiceIntent.Battery)
        assertTrue(Logic.parseVoice("mummy ko call karo")
            is Logic.VoiceIntent.Unknown)
        // Volume + brightness together runs both as one sequence.
        val both = Logic.parseVoice("volume aur brightness dono kam kar")
        assertTrue(both is Logic.VoiceIntent.Command)
        val seq = (both as Logic.VoiceIntent.Command).command
        assertEquals("sequence", seq.getString("action"))
        assertEquals(2, seq.getJSONArray("commands").length())
    }
}

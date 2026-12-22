package inc.`fun`.joyride

import org.json.JSONObject
import java.util.Locale

/** Pure logic shared by voice, memory and live-frame code. Unit-tested. */
internal object Logic {
    private val devanagari = listOf(
        // Shade/QS vocabulary first: multi-word phrases must be
        // replaced before their single words are.
        "क्विक सेटिंग्स" to "quick settings", "क्विक सेटिंग" to "quick settings",
        "नोटिफिकेशन हटाओ" to "notification hatao",
        "नोटिफिकेशन हटाना" to "notification hatana",
        "नोटिफिकेशन डिसमिस" to "notification dismiss",
        "ऊपर वाला" to "upar wala", "ऊपर वाले" to "upar wale",
        "ऊपर वाली" to "upar wali", "ऊपर से" to "upar se",
        "स्लाइडर" to "slider", "पैनल" to "panel", "शेड" to "shade",
        "ज़्यादा" to "zyada", "ज्यादा" to "zyada", "ज्याादा" to "zyada",
        "थोड़ा" to "thoda", "थोड़ी" to "thodi", "थोड़े" to "thode",
        "आधी" to "aadhi", "आधा" to "aadha", "आधे" to "aadhe",
        "हटाओ" to "hatao", "हटाना" to "hatana", "डिसमिस" to "dismiss",
        "रोशनी" to "brightness", "बढ़ायो" to "badhao", "घटाओ" to "ghatao",
        "बटन" to "button", "टैप" to "tap", "स्क्रीन" to "screen",
        "देखकर" to "dekh kar", "देख के" to "dekh ke", "देखो" to "dekho",
        "देख" to "dekh", "चुनो" to "choose", "सही" to "sahi",
        "एलिमेंट" to "element", "परसेंट" to "percent", "प्रतिशत" to "percent",
        "पूरा" to "poora", "फुल" to "full", "बहुत" to "bahut",
        "बिल्कुल" to "bilkul", "एयरप्लेन" to "airplane",
        "फ्लाइट मोड" to "flight mode", "लोकेशन" to "location",
        "रोटेशन" to "rotation", "मोबाइल" to "mobile", "डेटा" to "data",
        "मत" to "mat", "जाना" to "jaana", "जाओ" to "jao",
        "इस्तेमाल" to "use", "यूज़" to "use", "क्विक" to "quick",
        "वाली" to "wali", "वाला" to "wala", "वाले" to "wale",
        "बाईं" to "left", "दाईं" to "right", "तरफ" to "taraf",
        // Before the generic "टू" -> "to" below can corrupt it.
        "ब्लूटूथ" to "bluetooth",
        "नोटिफिकेशन सेंटर" to "notification center", "नोटिफिकेशन पैनल" to "notification center",
        "गो टू होम" to "go to home", "गो होम" to "go home", "कैन यू" to "can you",
        "ओपन" to "open", "गो" to "go", "टू" to "to", "सेंटर" to "center",
        "रिसेंट ऐप्स" to "recent apps", "रिसेंट एप्स" to "recent apps",
        "स्प्लिट स्क्रीन" to "split screen", "लॉक स्क्रीन" to "lock screen",
        "फोन लॉक" to "phone lock", "लॉक करो" to "lock karo", "लॉक" to "lock",
        "टॉर्च" to "torch", "फ्लैशलाइट" to "flashlight", "फ्लैश" to "flashlight",
        "वाईफाई" to "wifi", "वाइफाइ" to "wifi", "ब्लूटूथ" to "bluetooth",
        "एयरप्लेन मोड" to "airplane mode", "हॉटस्पॉट" to "hotspot",
        "ब्राइटनेस" to "brightness", "मोबाइल डेटा" to "mobile data",
        "कॉल करो" to "call karo", "कॉल" to "call", "मैसेज" to "message",
        "भेज दो" to "bhej do", "भेजो" to "bhejo",
        "सर्च करो" to "search karo", "सर्च" to "search", "ढूंढो" to "dhoondho",
        "बाएं" to "left", "बायें" to "left", "दाएं" to "right", "दायें" to "right",
        "चालू" to "on", "ऑन" to "on", "ऑफ" to "off",
        "फोटोज़" to "photos", "फोटो" to "photos", "तस्वीर" to "photos",
        "म्यूट" to "mute", "अनम्यूट" to "unmute", "साइलेंट" to "silent",
        "पॉज़" to "pause", "रिज़्यूम" to "resume", "फिर शुरू" to "resume",
        "दोबारा बोलो" to "repeat", "फिर बोलो" to "repeat",
        "मिटाओ" to "mitao", "डिलीट" to "delete",
        "फोन" to "phone", "कॉन्टैक्ट्स" to "contacts", "नोट्स" to "notes",
        "कैलेंडर" to "calendar", "ड्राइव" to "drive",
        "व्हाट्सएप" to "whatsapp", "वॉट्सएप" to "whatsapp", "वाट्सएप" to "whatsapp",
        "व्हाट्स ऐप" to "whatsapp", "whats app" to "whatsapp",
        "टर्मक्स" to "termux", "टर्मिनल" to "termux",
        "यूट्यूब" to "youtube", "यू ट्यूब" to "youtube",
        "इंस्टाग्राम" to "instagram", "इन्स्टाग्राम" to "instagram",
        "क्रोम" to "chrome", "कैमरा" to "camera", "गैलरी" to "gallery",
        "सेटिंग्स" to "settings", "सेटिंग" to "settings",
        "कैलकुलेटर" to "calculator", "घड़ी" to "clock", "क्लॉक" to "clock",
        "फाइल्स" to "files", "फाइल" to "files", "मैप्स" to "maps", "मैप" to "maps",
        "जीमेल" to "gmail", "ईमेल" to "gmail", "प्ले स्टोर" to "play store",
        "टेलीग्राम" to "telegram", "फेसबुक" to "facebook", "स्पॉटिफाई" to "spotify",
        "बैटरी" to "battery", "चार्ज" to "charge",
        "स्क्रीनशॉट" to "screenshot", "स्क्रीन शॉट" to "screenshot",
        "नोटिफिकेशन" to "notification", "नोटिफिकेशन्स" to "notification",
        "क्विक सेटिंग" to "quick settings",
        "खोल दो" to "khol do", "खोलो" to "kholo", "खोल" to "kholo",
        "चालू करो" to "kholo", "शुरू करो" to "kholo",
        "पीछे" to "peeche", "वापस" to "wapas", "होम" to "home",
        "ऊपर" to "upar", "नीचे" to "neeche", "स्क्रॉल" to "scroll",
        "आवाज़" to "volume", "आवाज" to "volume", "वॉल्यूम" to "volume",
        "बढ़ाओ" to "badhao", "बढ़ा दो" to "badhao", "तेज़ करो" to "badhao", "तेज करो" to "badhao",
        "कम करो" to "kam karo", "धीरे करो" to "kam karo",
        "कितने बजे" to "time", "कितना समय" to "time", "समय" to "time", "टाइम" to "time",
        "तारीख" to "date", "डेट" to "date", "कौन सा दिन" to "day", "आज क्या दिन" to "day",
        "कितनी है" to "kitni hai", "कितना है" to "kitna hai",
        "क्लिक करो" to "click karo", "क्लिक" to "click", "टैप करो" to "click karo",
        "दबाओ" to "dabao", "एंटर" to "enter",
        "लिखो" to "likho", "टाइप करो" to "likho",
        "बंद करो" to "band karo", "रुको" to "ruko",
        "हैलो" to "hello", "हेलो" to "hello", "नमस्ते" to "hello",
        "कैसे हो" to "kaise ho", "क्या कर सकते हो" to "kya kar sakte ho",
        "जर्विस" to "jarvis", "जार्विस" to "jarvis", "हे जार्विस" to "jarvis",
        "रूटीन" to "routine", "चलाओ" to "chalao",
        "रीसेंट" to "recent", "हाल के ऐप" to "recent",
        "स्टेटस" to "status",
        // Generic verbs last, so specific phrases above win first.
        "कर दो" to "kar do", "कर दे" to "kar de", "करो" to "karo",
        "कर" to "kar", "बंद" to "band",
    )

    fun normalizeVoice(raw: String?): String {
        var t = (raw ?: "").lowercase(Locale.ROOT)
        for ((from, to) in devanagari) t = t.replace(from, to)
        return t.replace(Regex("\\s+"), " ").trim()
    }

    private val secretMarkers = listOf(
        "password", "passwd", "otp", "one-time code", "cvv", "card number",
        "pin is", "pin:", "pin =", "secret key", "api key", "token is", "token:",
        "पासवर्ड", "ओटीपी",
    )

    fun containsSecret(text: String): Boolean {
        val t = text.lowercase(Locale.ROOT)
        return secretMarkers.any { t.contains(it) }
    }

    /** Result of parsing one spoken utterance. */
    sealed class VoiceIntent {
        data class Command(val command: JSONObject, val doneReply: String) : VoiceIntent()
        data class Reply(val reply: String) : VoiceIntent()
        data class Battery(val replyPrefix: String) : VoiceIntent()
        object Time : VoiceIntent()
        object Date : VoiceIntent()
        object Repeat : VoiceIntent()

        /**
         * Not handled locally. Honest failure in the user's language —
         * nothing is queued anywhere; Gemini Live may still manage it.
         */
        data class Unknown(
            val replyEn: String = "I could not do that here. Try Gemini Live, or say it another way.",
            val replyHi: String = "Ye main yahan nahi kar paya. Gemini Live try karo, ya dusre tareeke se bolo.",
            val replyBh: String = "Ii ham yahan na kar paile. Gemini Live try kari, ya dusra tareeka se boli.",
        ) : VoiceIntent() {
            /** Hinglish reply (parser default voice). */
            val reply: String get() = replyHi
        }
    }

    private val knownApps = listOf(
        "whatsapp" to "WhatsApp", "termux" to "Termux", "youtube" to "YouTube",
        "instagram" to "Instagram", "chrome" to "Chrome", "camera" to "Camera",
        "gallery" to "Gallery", "photos" to "Gallery", "settings" to "Settings",
        "calculator" to "Calculator", "clock" to "Clock", "gmail" to "Gmail",
        "telegram" to "Telegram", "facebook" to "Facebook", "spotify" to "Spotify",
        "maps" to "Maps", "play store" to "Play Store", "files" to "Files",
        "phone" to "Phone", "contacts" to "Contacts", "messages" to "Messages",
        "notes" to "Notes", "calendar" to "Calendar", "drive" to "Drive",
        "meet" to "Meet", "zoom" to "Zoom", "paytm" to "Paytm",
        "phonepe" to "PhonePe", "gpay" to "Google Pay", "google pay" to "Google Pay",
        "amazon" to "Amazon", "flipkart" to "Flipkart", "zomato" to "Zomato",
        "swiggy" to "Swiggy", "netflix" to "Netflix", "hotstar" to "Hotstar",
        "twitter" to "X", "snapchat" to "Snapchat", "linkedin" to "LinkedIn",
        "truecaller" to "Truecaller", "dialer" to "Phone",
    )

    /** Settings sections reachable by voice: phrase -> section id + label. */
    private val settingsSections = listOf(
        "wifi" to ("wifi" to "Wi-Fi"), "bluetooth" to ("bluetooth" to "Bluetooth"),
        "airplane" to ("airplane" to "Airplane mode"),
        "hotspot" to ("hotspot" to "Hotspot"),
        "mobile data" to ("data" to "Mobile data"),
        "data" to ("data" to "Mobile data"),
        "brightness" to ("display" to "Brightness"),
        "rotation" to ("display" to "Display"),
        "display" to ("display" to "Display"),
        "sound" to ("sound" to "Sound"),
        "volume" to ("sound" to "Sound"),
        "storage" to ("storage" to "Storage"),
        "location" to ("location" to "Location"), "gps" to ("location" to "Location"),
        "security" to ("security" to "Security"),
        "privacy" to ("privacy" to "Privacy"),
        "accessibility" to ("accessibility" to "Accessibility"),
        "language" to ("language" to "Language"),
        "about phone" to ("about" to "About phone"),
        "battery settings" to ("battery" to "Battery"),
        "app settings" to ("apps" to "Apps"),
        "notification settings" to ("notifications" to "Notifications"),
        "vpn" to ("vpn" to "VPN"), "nfc" to ("nfc" to "NFC"),
    )

    private fun act(action: String) = JSONObject().put("action", action)
    private fun openApp(name: String) =
        JSONObject().put("action", "open_app").put("app_name", name)
    private fun cmd(action: String, key: String, value: Any) =
        JSONObject().put("action", action).put(key, value)

    /**
     * Local quick commands: navigation, apps, volume, torch, settings,
     * search, typing, session control and spoken answers run instantly on
     * the phone. Calls/messages are never auto-sent, and anything else is
     * an honest Unknown — never a fake "sent it somewhere" reply.
     */
    fun parseVoice(raw: String?): VoiceIntent {
        var t = normalizeVoice(raw)
        for (filler in listOf("hey jarvis", "jarvis", "please", "kripya",
            "can you", "could you", "will you")) {
            t = t.replace(Regex("\\b" + Regex.escape(filler) + "\\b"), " ")
        }
        // Address fillers only at the start, so typed text keeps its words.
        t = t.replace(Regex("^(bhai|yaar|zara)\\s+"), "")
        t = t.replace(Regex("\\s+"), " ").trim()
            .replace(Regex("^[,. ]+"), "").replace(Regex("[,.?!]+$"), "").trim()
        fun has(vararg phrases: String) = phrases.any { t.contains(it) }
        fun word(w: String) = Regex("\\b" + Regex.escape(w) + "\\b").containsMatchIn(t)

        if (t.isEmpty() || t == "hello" || has("kaise ho", "kya haal"))
            return VoiceIntent.Reply("Ji, main sun raha hoon. Bolo kya karna hai")
        if (has("kya kar sakte ho", "kya kya kar", "madad") || t == "help")
            return VoiceIntent.Reply(
                "Bahut kuch kar sakta hoon: koi bhi app kholna, home, back, " +
                    "recent apps, notifications, screenshot, volume, torch, wifi aur " +
                    "baaki settings, scroll, click, type, search, battery aur time " +
                    "batana. Mushkil kaam ke liye Gemini Live start karo. Bolo jaise: " +
                    "WhatsApp kholo, ya volume badhao")
        if (has("repeat", "phir bolo", "phir se bolo", "dobara", "kya bola tha"))
            return VoiceIntent.Repeat
        if (has("battery", "charge kitna", "kitna charge"))
            return VoiceIntent.Battery("Battery")
        if (word("time") || has("kitne baje", "baje hain", "baje hai"))
            return VoiceIntent.Time
        if (word("date") || word("day") || has("aaj kya hai", "tarikh"))
            return VoiceIntent.Date

        // Calls/messages: never auto-send from local voice.
        if (has("call karo", "ko call", "call kar do", "phone karo",
                "message bhejo", "message bhej", "sms bhejo", "bhej do",
                "bhejo", "message karo", "whatsapp karo", "whatsapp par") &&
            !has("kholo", "open")) {
            return VoiceIntent.Unknown(
                "I do not send calls or messages by myself. Open the app and confirm there, or ask Gemini Live to draft it.",
                "Call ya message main khud nahi bhejta. App khol kar wahan confirm karo, ya Gemini Live se draft karwao.",
                "Call ya message ham khud na bheji. App khol ke wahan confirm kari, ya Gemini Live se draft karwai.")
        }

        // Session / mic / live-screen / Gemini control.
        if (has("session band", "session stop", "stop session", "hangup",
                "band karo session") || t == "stop")
            return VoiceIntent.Command(act("stop_session"), "Session band kar diya")
        if (has("gemini live start", "gemini start", "realtime start"))
            return VoiceIntent.Command(act("gemini_start"), "Gemini Live start kar diya")
        if (has("gemini live band", "gemini band", "gemini stop", "realtime band"))
            return VoiceIntent.Command(act("gemini_stop"), "Gemini Live band kar diya")
        if (has("live screen band", "live screen off", "screen share band"))
            return VoiceIntent.Command(act("live_screen_off"), "Live Screen band kar diya")
        if (has("live screen on", "live screen start", "live screen kholo",
                "screen share karo"))
            return VoiceIntent.Reply(
                "Live Screen ke liye app me Live screen dabakar permission " +
                    "deni hogi, wo main khud nahi de sakta")
        if (has("resume", "phir shuru", "continue karo", "aage badho"))
            return VoiceIntent.Command(act("resume"), "Phir se shuru kar diya")
        if (has("pause", "ruk jao", "thodi der ruko") || t == "ruko")
            return VoiceIntent.Command(act("pause"),
                "Ruk gaya, resume bolo to phir shuru karunga")
        if (has("mic mute", "mute karo mic", "mic band"))
            return VoiceIntent.Command(act("mute"), "Mic mute kar diya")
        if (has("mic unmute", "unmute karo mic", "mic on", "mic kholo"))
            return VoiceIntent.Command(act("unmute"), "Mic on kar diya")

        // ---- Deterministic system-control planner ----
        // Shade/QS intents run before settings sections, app opening,
        // scroll and generic click, so "volume slider dekh ke kam kar"
        // or "wifi on kar" can never fall into Settings. Only an
        // explicit, non-negated "settings" mention routes to Settings.
        fun phraseIndex(p: String): Int =
            if (p.any { it.code > 127 }) t.indexOf(p)
            else Regex("\\b" + Regex.escape(p) + "\\b").find(t)?.range?.first ?: -1
        fun lastMarker(markers: List<String>): Int =
            markers.maxOf { phraseIndex(it) }
        fun anyMarker(markers: List<String>): Boolean = lastMarker(markers) >= 0

        val settingsNegated = Regex(
            "\\bsettings?\\b[^,.]{0,24}\\b(mat|nahi|nahin|na)\\b" +
                "|\\b(mat|nahi|nahin|bina)\\b[^,.]{0,24}\\bsettings?\\b" +
                "|settings ke bina|bina settings"
        ).containsMatchIn(t)
        val settingsWord = Regex("\\bsettings?\\b").containsMatchIn(
            t.replace("quick settings", " ").replace("quick setting", " "))
        val explicitSettings = settingsWord && !settingsNegated
        val panelPhrase = has("slider", "panel", "shade", "quick settings",
            "quick setting", "upar wala", "upar wale", "upar wali",
            "upar se", "qs panel", "control panel")
        val explicitPanel = panelPhrase || settingsNegated
        val via = if (explicitPanel) "shade" else "auto"
        val panelPrefix = if (explicitPanel) "Upar wale panel se " else ""

        // Amounts: thoda = 1 step/small, bahut/zor se = 3 steps,
        // aadha = 50, full/max = 100, min/bilkul kam = 10.
        val pctLevel = Regex("(\\d{1,3})\\s*(percent|%|parsent)").find(t)
            ?.groupValues?.get(1)?.toIntOrNull()
        val hindiPct = listOf("das" to 10, "bees" to 20, "tees" to 30,
            "chalis" to 40, "pachas" to 50, "saath" to 60, "sattar" to 70,
            "assi" to 80, "nabbe" to 90, "sau" to 100)
            .firstOrNull { has(it.first + " percent", it.first + " parsent") }?.second
        val wordLevel = when {
            anyMarker(listOf("aadha", "aadhi", "aadhe", "half")) -> 50
            anyMarker(listOf("full", "maximum", "max", "poora", "pura",
                "poori", "puri")) -> 100
            has("bilkul kam", "sabse kam") ||
                anyMarker(listOf("minimum", "min")) -> 10
            else -> null
        }
        val bareNumLevel = if (pctLevel == null && !has("step", "baar"))
            Regex("\\b(\\d{1,3})\\b").find(t)?.groupValues?.get(1)?.toIntOrNull()
        else null
        val explicitSteps = Regex("(\\d{1,2})\\s*(step|steps)").find(t)
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: listOf("ek step" to 1, "do step" to 2, "teen step" to 3,
                "char step" to 4, "paanch step" to 5)
                .firstOrNull { has(it.first) }?.second
        val steps = explicitSteps?.coerceIn(1, 10) ?: when {
            anyMarker(listOf("thoda", "thodi", "thode", "slight", "little")) -> 1
            anyMarker(listOf("bahut", "bahot", "bohot", "zor se", "jor se",
                "kaafi", "kafi")) -> 3
            else -> 1
        }
        // Direction by last marker, so "bahut zyada hai, kam kar" is down
        // and "kam hai, zyada kar do" is up. Spellings: zyada/zyaada/
        // jyada/jyaada, badhao/badhayo, ghatao/ghatayo.
        val upIdx = lastMarker(listOf("badhao", "badhayo", "badha", "badhana",
            "zyada", "zyaada", "jyada", "jyaada", "jada", "tez", "increase",
            "upar karo", "up", "uncha", "ooncha", "loud", "bright", "more"))
        val downIdx = lastMarker(listOf("kam", "ghatao", "ghatayo", "ghata",
            "dheere", "down", "decrease", "halki", "halka", "dim", "slow",
            "neeche karo", "less", "कम"))
        val direction = when {
            upIdx > downIdx -> "up"
            downIdx > upIdx -> "down"
            else -> null
        }
        val volumeContext = has("volume", "awaaz", "awaz", "sound", "speaker") ||
            anyMarker(listOf("mute", "unmute", "silent"))
        val brightnessContext = has("brightness", "roshni", "ujala") ||
            (has("screen", "display") &&
                anyMarker(listOf("halki", "dim", "bright")))

        fun volumeCmd(dir: String?, level: Int?): JSONObject {
            val c = act("volume")
            if (dir != null) c.put("direction", dir)
            if (level != null) c.put("level", level.coerceIn(0, 100))
            if (dir == "up" || dir == "down") c.put("steps", steps)
            c.put("via", via).put("explicit_panel", explicitPanel)
            return c
        }
        fun brightnessCmd(dir: String?, level: Int?): JSONObject {
            val c = act("brightness")
            if (dir != null) c.put("direction", dir)
            if (level != null) c.put("level", level.coerceIn(0, 100))
            if (dir != null && anyMarker(listOf("thoda", "thodi", "thode",
                    "slight", "little"))) c.put("amount", "small")
            c.put("via", via).put("explicit_panel", explicitPanel)
            return c
        }

        // Dismiss a notification (named one keeps its text).
        if (has("notification", "notifications") &&
            (anyMarker(listOf("dismiss", "hatao", "hata do", "hatana",
                "remove", "clear", "mitao")) ||
                (has("is notification", "ye notification", "yeh notification",
                    "us notification") && has("band")))) {
            var named = Regex("(.+?)\\s+(?:wali|wala|wale|ki|ka)?\\s*" +
                "notifications?\\b").find(t)?.groupValues?.get(1) ?: ""
            for (strip in listOf("dismiss", "hatao", "hatana", "remove",
                "clear", "mitao", "band", "karo", "kar", "do", "ko", "is",
                "ye", "yeh", "us", "woh", "saari", "sab", "all", "ek",
                "upar", "wali", "wala", "wale", "please", "zara")) {
                named = named.replace(
                    Regex("\\b" + Regex.escape(strip) + "\\b"), " ")
            }
            named = named.replace(Regex("\\s+"), " ").trim()
            val c = act("dismiss_notification")
            if (named.isNotEmpty() && named.length <= 60) c.put("text", named)
            return VoiceIntent.Command(c, if (named.isNotEmpty())
                "$named wali notification dismiss kar di"
            else "Notification dismiss kar di")
        }

        // Volume and brightness together: run both as one sequence.
        if (volumeContext && brightnessContext &&
            has("dono", "aur", " and ") &&
            (direction != null || pctLevel != null || wordLevel != null)) {
            val level = pctLevel ?: hindiPct ?: wordLevel
            val seq = org.json.JSONArray()
                .put(volumeCmd(if (level != null) null else direction, level))
                .put(brightnessCmd(if (level != null) null else direction, level))
            return VoiceIntent.Command(
                act("sequence").put("commands", seq),
                "Volume aur brightness dono kar diye")
        }

        // Volume: level, mute/unmute, direction, or just show the slider.
        if (volumeContext) {
            val level = pctLevel ?: hindiPct ?: bareNumLevel
            val mute = anyMarker(listOf("mute", "silent")) ||
                has("awaaz band", "volume band", "sound band", "speaker band",
                    "volume bandh", "awaaz bandh", "chup karo")
            val unmute = anyMarker(listOf("unmute")) ||
                has("silent hatao", "silent band", "silent off",
                    "silent mode off", "awaaz on", "volume on",
                    "sound on", "awaaz chalao", "volume chalao")
            val skipForSettings = explicitSettings &&
                has("kholo", "open", "dikhao") && direction == null &&
                level == null && wordLevel == null && !mute && !unmute
            if (!skipForSettings) {
                when {
                    level != null -> return VoiceIntent.Command(
                        volumeCmd(null, level),
                        panelPrefix + "Volume ${level.coerceIn(0, 100)} " +
                            "percent kar diya")
                    unmute -> return VoiceIntent.Command(
                        volumeCmd("unmute", null),
                        panelPrefix + "Awaaz on kar diya")
                    mute -> return VoiceIntent.Command(
                        volumeCmd("mute", null),
                        panelPrefix + "Phone silent kar diya")
                    wordLevel != null -> return VoiceIntent.Command(
                        volumeCmd(null, wordLevel),
                        panelPrefix + "Volume $wordLevel percent kar diya")
                    direction != null -> return VoiceIntent.Command(
                        volumeCmd(direction, null), panelPrefix +
                            if (direction == "up") "Volume badha diya"
                            else "Volume kam kar diya")
                    has("slider") && has("kholo", "dikhao", "open", "dekh") ->
                        return VoiceIntent.Command(act("quick_settings"),
                            "Upar wala panel khol diya, volume slider wahi hai")
                }
            }
        }

        // Brightness: an explicit "settings" mention keeps the old
        // display-settings route ("brightness badhao settings").
        if (brightnessContext && !explicitSettings) {
            val level = pctLevel ?: hindiPct ?: bareNumLevel ?: wordLevel
            when {
                level != null -> return VoiceIntent.Command(
                    brightnessCmd(null, level),
                    panelPrefix + "Brightness ${level.coerceIn(0, 100)} " +
                        "percent kar di")
                direction != null -> return VoiceIntent.Command(
                    brightnessCmd(direction, null), panelPrefix +
                        if (direction == "up") "Brightness badha di"
                        else "Brightness kam kar di")
                has("band") -> return VoiceIntent.Command(
                    brightnessCmd(null, 10),
                    panelPrefix + "Brightness bilkul kam kar di")
                has("slider") && has("kholo", "dikhao", "open", "dekh") ->
                    return VoiceIntent.Command(act("quick_settings"),
                        "Upar wala panel khol diya, brightness slider wahi hai")
            }
        }

        // A slider dragged left/right with no kam/zyada verb: drag the
        // shade slider itself (volume/brightness if named, else top one).
        if (has("slider")) {
            val leftIdx = lastMarker(listOf("left", "baayein", "baayen",
                "baayi"))
            val rightIdx = lastMarker(listOf("right", "daayein", "daayen",
                "daayi"))
            val sliderDir = when {
                leftIdx > rightIdx -> "left"
                rightIdx > leftIdx -> "right"
                !volumeContext && !brightnessContext && direction == "down" ->
                    "left"
                !volumeContext && !brightnessContext && direction == "up" ->
                    "right"
                else -> null
            }
            if (sliderDir != null) {
                val which = when {
                    volumeContext -> "volume"
                    brightnessContext -> "brightness"
                    else -> "top"
                }
                val amount = when {
                    anyMarker(listOf("aadha", "aadhi", "half")) -> "half"
                    anyMarker(listOf("full", "poora", "pura", "bahut",
                        "bahot")) -> "full"
                    else -> "small"
                }
                return VoiceIntent.Command(
                    act("shade_slider").put("which", which)
                        .put("direction", sliderDir).put("amount", amount),
                    "Slider $sliderDir kar diya")
            }
        }

        // Quick-settings tiles: on/off/toggle never opens Settings.
        // Torch keeps the existing flashlight action.
        val onIdx = lastMarker(listOf("on", "chalao", "chalu", "enable",
            "activate", "lagao", "start karo", "jala do", "jalao"))
        val offIdx = lastMarker(listOf("off", "band", "bandh", "disable",
            "bujhao"))
        val toggleIdx = lastMarker(listOf("toggle", "switch karo",
            "switch kar"))
        val tileState = when {
            onIdx < 0 && offIdx < 0 && toggleIdx < 0 -> null
            toggleIdx > onIdx && toggleIdx > offIdx -> "toggle"
            onIdx > offIdx -> "on"
            else -> "off"
        }
        if (has("torch", "flashlight") &&
            !(explicitSettings && has("kholo", "open", "dikhao"))) {
            val command = act("flashlight")
            when {
                tileState == "on" ||
                    (tileState == null && has("kholo", "open")) ->
                    command.put("on", true)
                tileState == "off" -> command.put("on", false)
            }
            return VoiceIntent.Command(command, when (tileState) {
                "off" -> "Torch band kar di"
                "toggle" -> "Torch toggle kar di"
                else -> "Torch jala di"
            })
        }
        if (tileState != null && !explicitSettings) {
            val tiles = listOf(
                Triple("wifi", "Wi-Fi", listOf("wifi", "wi-fi", "wi fi")),
                Triple("bluetooth", "Bluetooth",
                    listOf("bluetooth", "blue tooth")),
                Triple("airplane", "Airplane mode", listOf("airplane",
                    "aeroplane", "flight mode", "plane mode")),
                Triple("mobile_data", "Mobile data", listOf("mobile data",
                    "internet data", "data")),
                Triple("hotspot", "Hotspot", listOf("hotspot", "hot spot")),
                Triple("location", "Location", listOf("location", "gps")),
                Triple("nfc", "NFC", listOf("nfc")),
                Triple("rotation", "Auto-rotate", listOf("rotation",
                    "auto rotate", "auto-rotate", "screen rotate",
                    "rotate screen")),
                Triple("dnd", "Do Not Disturb", listOf("dnd",
                    "do not disturb", "disturb mat karo")),
            )
            val candidates = tiles.map { it to lastMarker(it.third) }
                .filter { it.second >= 0 }
            if (candidates.size > 1 && has("dono", "aur", " and ")) {
                val seq = org.json.JSONArray()
                for ((tile, _) in candidates.take(2)) {
                    seq.put(act("qs_tile").put("tile", tile.first)
                        .put("state", tileState))
                }
                return VoiceIntent.Command(
                    act("sequence").put("commands", seq),
                    "Dono toggles kar diye")
            }
            candidates.maxByOrNull { it.second }?.let { (tile, _) ->
                return VoiceIntent.Command(
                    act("qs_tile").put("tile", tile.first)
                        .put("state", tileState),
                    when (tileState) {
                        "on" -> "${tile.second} on kar diya"
                        "off" -> "${tile.second} band kar diya"
                        else -> "${tile.second} toggle kar diya"
                    })
            }
        }

        // Opening the shade itself: notification panel vs quick settings.
        if (has("quick settings", "quick setting", "qs panel",
                "control panel"))
            return VoiceIntent.Command(act("quick_settings"),
                "Quick settings khol di")
        if (!explicitSettings && has("notification", "notifications") &&
            has("panel", "center", "centre", "shade", "kholo", "khol do",
                "open", "dikhao", "upar"))
            return VoiceIntent.Command(act("notifications"),
                "Notifications khol diye")
        if (has("upar se") && has("kheech", "khinch", "pull", "swipe"))
            return VoiceIntent.Command(act("notifications"),
                "Notifications khol diye")
        if ((panelPhrase && settingsNegated) ||
            has("upar wala panel", "upar wale panel", "upar wali panel",
                "panel use", "panel kholo", "panel khol do"))
            return VoiceIntent.Command(act("quick_settings"),
                "Quick settings khol di")
        if (has("shade kholo", "shade khol do", "open shade"))
            return VoiceIntent.Command(act("notifications"),
                "Notifications khol diye")

        // Global navigation.
        if (has("notification center", "notification panel", "notifications kholo",
                "notification kholo", "open notifications") || t == "notifications")
            return VoiceIntent.Command(act("notifications"), "Notifications khol diye")
        if (has("quick settings"))
            return VoiceIntent.Command(act("quick_settings"), "Quick settings khol di")
        if (has("split screen"))
            return VoiceIntent.Command(act("split_screen"), "Split screen kar diya")
        if (has("lock screen", "phone lock", "lock karo", "screen lock"))
            return VoiceIntent.Command(act("lock_screen"), "Phone lock kar diya")
        if (has("screenshot"))
            return VoiceIntent.Command(act("system_screenshot"), "Screenshot le liya")
        if (has("recent apps", "recent kholo", "haale ke app") || t == "recents" ||
            t == "recent")
            return VoiceIntent.Command(act("recents"), "Recent apps khol diye")
        if (has("go to home", "go home", "home jao", "home screen", "home par",
                "ghar jao") || t == "home")
            return VoiceIntent.Command(act("home"), "Home screen par aa gaya")
        if (has("go back", "peeche jao", "wapas jao", "back karo") || t == "back" ||
            t == "peeche" || t == "wapas")
            return VoiceIntent.Command(act("back"), "Peeche gaya")
        if (has("app band karo", "close app", "app close", "ye band karo") ||
            t == "close karo")
            return VoiceIntent.Command(act("close_app"), "App band karke home aa gaya")

        // Settings sections: only explicit settings/kholo asks land here now;
        // on/off toggles were handled as qs_tile above.
        for ((phrase, sectionLabel) in settingsSections) {
            if (t.contains(phrase) && has("kholo", "open", "settings", "on karo",
                    "off karo", "band karo", "chalao", "dikhao")) {
                val (section, label) = sectionLabel
                val toggleNote = if (has("on karo", "off karo", "band karo"))
                    " — toggle wahi se dabana hoga, Android mujhe seedha nahi " +
                        "badalne deta" else ""
                return VoiceIntent.Command(cmd("open_settings", "section", section),
                    "$label settings khol di$toggleNote")
            }
        }
        if (has("settings kholo", "open settings") || t == "settings")
            return VoiceIntent.Command(openApp("Settings"), "Settings khol di")

        // Screen-aware tap: a named target clicks locally; an unnamed
        // "is button ko tap kar" is an honest Unknown instead of a guess.
        val observeAsk = has("observe") ||
            (has("screen dekh", "screen dekho", "screen check") &&
                has("choose", "element", "sahi")) ||
            t == "screen dekho" || t == "screen dekh lo" ||
            has("screen dekh kar batao", "screen dekh ke batao")
        if (observeAsk)
            return VoiceIntent.Command(act("observe"),
                "Screen dekh raha hoon, phir sahi element choose karunga")
        val tapVerb = anyMarker(listOf("tap", "click", "dabao", "press"))
        if (tapVerb && !has("enter") &&
            !(has("likho", "type karo", "search karo") &&
                !has("button", "btn"))) {
            if (has("scroll", "long press"))
                return VoiceIntent.Unknown(
                    "I cannot pick that element from here. Name the button, or ask Gemini Live while looking at the screen.",
                    "Wo element main yahan se choose nahi kar paya. Button ka naam bolo, ya screen dekhte hue Gemini Live se bolo.",
                    "U element ham yahan se choose na kar paile. Button ke naam boli, ya screen dekhte hue Gemini Live se boli.")
            var target = t
            for (strip in listOf("screen par", "screen pe", "upar wala",
                "upar wale", "upar wali", "neeche wala", "button ko",
                "button par", "button pe", "tap karo", "tap kar do",
                "tap kar", "click karo", "click kar do", "click kar",
                "press karo", "press kar", "ek baar", "button", "btn",
                "tap", "click", "dabao", "press", "ko", "par", "pe", "is",
                "ye", "yeh", "us", "woh", "wala", "wali", "wale", "sahi",
                "element", "option", "kar do", "karo", "kar", "do",
                "zara", "bhai", "yaar")) {
                target = target.replace(
                    Regex("\\b" + Regex.escape(strip) + "\\b"), " ")
            }
            target = target.replace(Regex("\\s+"), " ").trim()
            if (target.isEmpty() || target.length > 60 ||
                target in setOf("kuch", "koi", "ye wala", "is wala"))
                return VoiceIntent.Unknown(
                    "I cannot pick that element from here. Name the button, or ask Gemini Live while looking at the screen.",
                    "Wo element main yahan se choose nahi kar paya. Button ka naam bolo, ya screen dekhte hue Gemini Live se bolo.",
                    "U element ham yahan se choose na kar paile. Button ke naam boli, ya screen dekhte hue Gemini Live se boli.")
            return VoiceIntent.Command(cmd("click_text", "text", target),
                "$target par click kar diya")
        }

        // Scroll / swipe.
        val scrollDir = when {
            has("scroll up", "upar scroll", "page up") -> "up"
            has("scroll down", "neeche scroll", "page down") -> "down"
            has("left swipe", "swipe left", "left scroll", "baayein") -> "left"
            has("right swipe", "swipe right", "right scroll", "daayein") -> "right"
            has("scroll", "neeche karo", "neeche jao") -> "down"
            t == "upar" || has("upar jao", "upar karo") -> "up"
            t == "neeche" -> "down"
            else -> null
        }
        if (scrollDir != null)
            return VoiceIntent.Command(cmd("scroll", "direction", scrollDir),
                when (scrollDir) {
                    "up" -> "Upar scroll kar diya"
                    "left" -> "Left kar diya"
                    "right" -> "Right kar diya"
                    else -> "Neeche scroll kar diya"
                })

        // Type / search / click with free text.
        extractAfter(t, listOf("likh do ", "likho ", "type karo ", "type "))
            ?.let { return VoiceIntent.Command(cmd("type_text", "text", it),
                "Likh diya: $it") }
        extractBefore(t, listOf(" likho", " likh do", " type karo"))
            ?.let { return VoiceIntent.Command(cmd("type_text", "text", it),
                "Likh diya: $it") }
        extractAfter(t, listOf("search karo ", "search ", "dhoondho ",
            "google karo ", "google par "))
            ?.let { q ->
                val query = q.replace(" dhoondho", "").replace(" search karo", "")
                    .trim()
                if (query.isNotEmpty())
                    return VoiceIntent.Command(cmd("search", "query", query),
                        "$query search kar diya")
            }
        extractBefore(t, listOf(" search karo", " dhoondho", " google karo"))
            ?.let { return VoiceIntent.Command(cmd("search", "query", it),
                "$it search kar diya") }
        if (has("enter dabao", "enter karo") || t == "enter")
            return VoiceIntent.Command(act("press_enter"), "Enter daba diya")
        if (has("backspace", "mitao", "delete karo", "ek akshar hatao"))
            return VoiceIntent.Command(cmd("press_key", "key", "backspace"),
                "Mita diya")
        if (has("click", "tap", "dabao")) {
            var target = t
            for (strip in listOf("par click karo", "click karo", "click kar do",
                "par tap karo", "tap karo", "click", "tap", "dabao", "par", "ko")) {
                target = target.replace(strip, " ")
            }
            target = target.replace(Regex("\\s+"), " ").trim()
            if (target.isNotEmpty() && target.length <= 60)
                return VoiceIntent.Command(cmd("click_text", "text", target),
                    "$target par click kar diya")
        }
        if (has("status", "kaisa hai phone", "phone kaisa"))
            return VoiceIntent.Command(act("status"),
                "Phone theek chal raha hai, main sun raha hoon")

        // Routines.
        if (t.startsWith("routine ") || has("routine chalao", "routine run")) {
            val name = t.replace("routine chalao", "").replace("routine run", "")
                .replace("routine", "").trim()
            if (name.isNotEmpty())
                return VoiceIntent.Command(cmd("routine_run", "name", name),
                    "Routine $name chala diya")
        }

        // Open any app: known names first, then free-form "<app> kholo".
        for ((key, label) in knownApps) {
            if (t.contains(key) && (has("kholo", "khol do", "open", "chalao",
                    "start karo", "launch") || t == key))
                return VoiceIntent.Command(openApp(label), "$label khol diya")
        }
        val app = extractApp(t)
        if (app != null) return VoiceIntent.Command(openApp(app), "$app khol diya")

        return VoiceIntent.Unknown()
    }

    private fun extractAfter(t: String, prefixes: List<String>): String? {
        for (prefix in prefixes) {
            val i = t.indexOf(prefix)
            if (i >= 0) {
                val rest = t.substring(i + prefix.length).trim()
                if (rest.isNotEmpty() && rest.length <= 200 && rest != "karo") return rest
            }
        }
        return null
    }

    private fun extractBefore(t: String, suffixes: List<String>): String? {
        for (suffix in suffixes) {
            if (t.endsWith(suffix) && t.length > suffix.length) {
                val head = t.removeSuffix(suffix).trim()
                if (head.isNotEmpty() && head.length <= 200) return head
            }
        }
        return null
    }

    private fun extractApp(t: String): String? {
        for (k in listOf("open ", "kholo ", "khol do ", "launch ", "start karo "))
            if (t.startsWith(k)) return cleanApp(t.substring(k.length))
        for (suffix in listOf(" kholo", " khol do", " open karo", " chalao",
            " start karo", " launch karo")) {
            if (t.endsWith(suffix))
                return cleanApp(t.removeSuffix(suffix))
        }
        return null
    }

    private fun cleanApp(s: String): String? {
        val v = s.trim().removePrefix("app ").removePrefix("the ")
            .removeSuffix(" app").trim()
        if (v.isEmpty() || v.length > 40) return null
        if (v in setOf("home", "back", "settings", "notification", "notifications",
                "recent", "recents", "volume", "torch", "flashlight")) return null
        return v.replaceFirstChar { it.uppercase(Locale.ROOT) }
    }

    /** Stale-generation guard for dispatch commands. */
    fun isStale(expected: Long?, current: Long): Boolean =
        expected != null && expected != current
}

/** Small ring buffer of live-screen frames with change detection. */
internal class FrameRingBuffer<T>(private val capacity: Int = 8) {
    data class Entry<T>(
        val value: T,
        val timestampMs: Long,
        val generation: Long,
        val hash: Long,
        val changed: Boolean,
    )

    private val entries = ArrayDeque<Entry<T>>()
    var totalFrames = 0L
        private set
    var changedFrames = 0L
        private set

    @Synchronized
    fun add(value: T, timestampMs: Long, generation: Long, hash: Long): Entry<T> {
        val changed = entries.lastOrNull()?.hash != hash
        val entry = Entry(value, timestampMs, generation, hash, changed)
        entries.addLast(entry)
        while (entries.size > capacity) entries.removeFirst()
        totalFrames++
        if (changed) changedFrames++
        return entry
    }

    @Synchronized fun latest(): Entry<T>? = entries.lastOrNull()
    @Synchronized fun size(): Int = entries.size
    @Synchronized fun clear() = entries.clear()

    companion object {
        /** Cheap perceptual hash over sampled bytes of a JPEG/bitmap buffer. */
        fun sampleHash(bytes: ByteArray): Long {
            if (bytes.isEmpty()) return 0
            var hash = 1469598103934665603L
            val step = maxOf(1, bytes.size / 512)
            var i = 0
            while (i < bytes.size) {
                hash = (hash xor (bytes[i].toLong() and 0xff)) * 1099511628211L
                i += step
            }
            return hash xor bytes.size.toLong()
        }
    }
}

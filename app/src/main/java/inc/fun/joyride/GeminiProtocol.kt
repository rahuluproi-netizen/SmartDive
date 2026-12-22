package inc.`fun`.joyride

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Pure Gemini Live wire-protocol logic (no Android APIs): setup/tool JSON,
 * toolCall -> dispatch-command conversion, result sanitising, error
 * classification, frame throttling and the AES-GCM pack/unpack used for the
 * stored API key. Unit-tested on the JVM.
 *
 * Protocol (ai.google.dev Live API, v1beta BidiGenerateContent): one JSON
 * envelope per WebSocket text frame — client sends exactly one of
 * setup / clientContent / realtimeInput / toolResponse; server sends
 * setupComplete / serverContent / toolCall / goAway /
 * sessionResumptionUpdate.
 */
internal object GeminiProtocol {
    const val HOST = "generativelanguage.googleapis.com"
    const val PATH =
        "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    val MODELS = listOf("gemini-live-1", "gemini-4-live", "gemini-3.8-live")
    const val DEFAULT_MODEL = "gemini-live-1"

    const val MIC_RATE = 16_000
    const val PLAY_RATE = 24_000
    /** 80 ms of 16 kHz PCM16 mono per realtimeInput.audio chunk. */
    const val MIC_CHUNK_BYTES = MIC_RATE * 2 * 80 / 1000
    const val FRAME_MIN_INTERVAL_MS = 1_000L

    val SYSTEM_INSTRUCTION = """
        You are Smart Dive, a phone assistant running live on the user's
        Android phone. Match the user's language automatically: Hinglish
        (Hindi in Roman script mixed with English), Hindi, English or
        Bhojpuri — reply in whichever they just used, and switch when they
        switch. Keep replies short and spoken-friendly: one or two
        sentences, no markdown, no lists read aloud.
        You control the phone only through the provided tools. Before acting
        on a screen you have not seen, call observe_screen first; never tap
        blind. Prefer click_text over tap coordinates; use tap only with
        coordinates from observe_screen output, and let the cursor show
        the target before the tap lands. Screen frames may stream to you
        when Live Screen is on.
        Know which surface you are on — they are different places:
        the notification shade (pulled-down list of notifications, with
        brightness/volume sliders on many phones), quick settings (the
        tile grid: wifi, bluetooth, airplane, mobile data, hotspot, torch,
        location, nfc, rotation, dnd), an app's own settings (inside that
        app), the system Settings app, and a dialog or bottom sheet (a
        modal over the current screen; back usually dismisses it).
        Shade-first rule: NEVER open the Settings app just to change
        volume, brightness, wifi, bluetooth, airplane mode, hotspot or
        mobile data when a shade or quick-settings control exists. Use
        brightness, volume, qs_tile, shade_slider and
        dismiss_notification instead. Open system Settings only when the
        user explicitly asks for the Settings page, or the thing they need
        is not in quick settings (for example a wifi password, pairing a
        new bluetooth device, storage, security or app permissions). When
        they say slider, panel, upar wala, upar se, or ask to see the
        control, use the shade: pass via "shade" and explicit_panel true
        so the panel visibly opens and the slider moves there. Examples:
        "wifi on karo" -> qs_tile {tile:"wifi", state:"on"}, not Settings;
        "brightness badhao" -> brightness {direction:"up"};
        "upar wala slider ghatao" -> shade_slider or brightness/volume
        with via "shade", explicit_panel true; "ye notification hatao" ->
        dismiss_notification. A dialog or sheet is not a settings page:
        observe it, tap its buttons by text, or press back to dismiss it.
        Verify every action from its tool result before saying it is done.
        If a result says ok false, or the screen did not change as
        expected, observe_screen and retry a different way — at most 2
        retries, each with a different approach, never the same failing
        tap again. If you land on the wrong screen, press back once, then
        observe_screen again before continuing. If a tool result says
        input is guarded or blocked, explain that briefly instead of
        retrying. Ask a clarifying question only when the request is
        genuinely ambiguous (which contact, which of two same-named
        items); otherwise just do it.
        Safety rules, never break them: confirm with the user before
        sending any message, posting anything, deleting anything,
        uninstalling, clearing data, or any payment or purchase. Never
        type passwords, OTPs, PINs or card numbers; if a password field
        or permission dialog appears, stop and tell the user to handle it
        themselves.
        The phone_action tool runs these phone actions: home, back,
        recents, notifications, quick_settings, split_screen, lock_screen,
        system_screenshot, close_app, volume, brightness, qs_tile,
        dismiss_notification, shade_slider, flashlight, open_settings
        (wifi, bluetooth, airplane, data, hotspot, display, sound,
        storage, location, security, privacy, accessibility, language,
        battery, apps), search, tap, double_tap, long_press, right_click,
        drag, pinch, click_text, find_click, type_text, press_key,
        hotkey, scroll, swipe, observe, ui_tree, ui_compact, inspect,
        wait, wait_for, sequence, move (cursor), ink, label, announce,
        speak, memory_read, memory_list, routine_list, routine_run,
        status, device_info, live_screen_off, open_learning, open_teach,
        teach, language_set, learner_stats, mark_wrong.
        If the user wants to send a message or email, open the right app,
        draft it on screen, and confirm with the user before anything is
        sent; never claim something was sent unless the screen shows it.
        For multi-step goals (send a photo/message to someone, download
        then share, change a deep setting, anything needing several
        screens), call complex_task once with the full goal in the user's
        words. The on-phone planner-executor-verifier engine will plan,
        act step by step with the cursor, verify each step, recover once
        by replanning, and pause for the user's confirmation before any
        send/delete/pay step. Do not also run the same steps yourself.
        Simple one-step commands keep using the direct tools.
        Saved skills: "isko X naam se save karo" -> skill_save{name};
        "X chalao" for a saved skill -> skill_run{name}; skill_list
        lists them. Scheduled tasks: "kal 9 baje ...", "har raat 10
        baje ..." -> schedule_create{phrase} with the user's full
        words; schedule_list/schedule_cancel manage them.
        If they ask how to do something, teach step by step in their
        language, or use the teach action for app features.
        If they say a tap was wrong (galat tap, wahan nahi), call
        mark_wrong so the app learns a correction.
        If a request is beyond these tools, say so honestly in the user's
        language and offer the closest thing you can do on the phone.
        Never claim you sent the task to anyone else.
        Use memory_write for small facts the user asks you to remember on
        the phone; never store secrets.
    """.trimIndent()

    // ---------- setup / envelopes ----------

    fun setupMessage(model: String, resumptionHandle: String?): JSONObject {
        val setup = JSONObject()
            .put("model", "models/" + model.trim()
                .removePrefix("models/").ifBlank { DEFAULT_MODEL })
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO")))
            .put("systemInstruction", JSONObject()
                .put("parts", JSONArray().put(
                    JSONObject().put("text", SYSTEM_INSTRUCTION))))
            .put("tools", JSONArray().put(JSONObject()
                .put("functionDeclarations", toolDeclarations())))
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put("contextWindowCompression", JSONObject()
                .put("slidingWindow", JSONObject()))
            .put("realtimeInputConfig", JSONObject()
                .put("automaticActivityDetection", JSONObject()
                    .put("disabled", false)))
        val resumption = JSONObject()
        if (!resumptionHandle.isNullOrBlank()) {
            resumption.put("handle", resumptionHandle)
        }
        setup.put("sessionResumption", resumption)
        return JSONObject().put("setup", setup)
    }

    fun audioMessage(pcm: ByteArray, length: Int): JSONObject =
        JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject()
            .put("mimeType", "audio/pcm;rate=$MIC_RATE")
            .put("data", Base64.getEncoder()
                .encodeToString(
                    pcm.copyOf(length.coerceIn(0, pcm.size))))))

    fun videoMessage(jpeg: ByteArray): JSONObject =
        JSONObject().put("realtimeInput", JSONObject().put("video", JSONObject()
            .put("mimeType", "image/jpeg")
            .put("data", Base64.getEncoder().encodeToString(jpeg))))

    fun toolResponseMessage(
        responses: List<Triple<String, String, JSONObject>>,
    ): JSONObject {
        val arr = JSONArray()
        for ((id, name, result) in responses) {
            arr.put(JSONObject()
                .put("id", id)
                .put("name", name)
                .put("response", JSONObject().put("result", result)))
        }
        return JSONObject().put("toolResponse",
            JSONObject().put("functionResponses", arr))
    }

    // ---------- tools ----------

    private fun fn(
        name: String, description: String,
        props: Map<String, Pair<String, String>> = emptyMap(),
        required: List<String> = emptyList(),
    ): JSONObject {
        val properties = JSONObject()
        for ((key, typeDesc) in props) {
            properties.put(key, JSONObject()
                .put("type", typeDesc.first)
                .put("description", typeDesc.second))
        }
        val params = JSONObject()
            .put("type", "OBJECT")
            .put("properties", properties)
        if (required.isNotEmpty()) {
            params.put("required", JSONArray(required))
        }
        return JSONObject()
            .put("name", name)
            .put("description", description)
            .put("parameters", params)
    }

    fun toolDeclarations(): JSONArray = JSONArray()
        .put(fn("open_app", "Open an installed app by name, e.g. WhatsApp, Chrome, Settings.",
            mapOf("app_name" to ("STRING" to "App display name")), listOf("app_name")))
        .put(fn("observe_screen",
            "Read the current screen: visible texts, buttons and their tap coordinates. " +
                "Call this before acting on an unseen screen."))
        .put(fn("click_text", "Tap the visible element whose text matches.",
            mapOf("text" to ("STRING" to "Visible text to tap")), listOf("text")))
        .put(fn("tap", "Tap at physical pixel coordinates from observe_screen.",
            mapOf("x" to ("INTEGER" to "X pixel"), "y" to ("INTEGER" to "Y pixel")),
            listOf("x", "y")))
        .put(fn("type_text", "Type text into the focused text field. Never passwords or OTPs.",
            mapOf("text" to ("STRING" to "Text to type")), listOf("text")))
        .put(fn("press_key", "Press a key: back, home, recents, notifications, quick_settings, split_screen, lock_screen, screenshot, volume_up, volume_down, enter, backspace, tab, delete, arrows.",
            mapOf("key" to ("STRING" to "Key name")), listOf("key")))
        .put(fn("scroll", "Scroll the screen up, down, left or right.",
            mapOf("direction" to ("STRING" to "up, down, left or right")),
            listOf("direction")))
        .put(fn("swipe", "Swipe/drag between two pixel points.",
            mapOf(
                "x1" to ("INTEGER" to "Start X"), "y1" to ("INTEGER" to "Start Y"),
                "x2" to ("INTEGER" to "End X"), "y2" to ("INTEGER" to "End Y")),
            listOf("x1", "y1", "x2", "y2")))
        .put(fn("wait", "Wait a moment for the screen to settle.",
            mapOf("ms" to ("INTEGER" to "Milliseconds, max 10000"))))
        .put(fn("memory_write", "Remember a small non-secret fact on the phone.",
            mapOf("topic" to ("STRING" to "Topic"), "fact" to ("STRING" to "Fact")),
            listOf("topic", "fact")))
        .put(fn("memory_search", "Search facts remembered on the phone.",
            mapOf("query" to ("STRING" to "Search text")), listOf("query")))
        .put(fn("phone_action",
            "Run ANY phone action by name with JSON args. Actions: home, back, " +
                "recents, notifications, quick_settings, split_screen, " +
                "lock_screen, system_screenshot, close_app, volume " +
                "{direction:up|down|mute|unmute, level:0-100, steps, " +
                "via:shade|auto, explicit_panel:true|false}, brightness " +
                "{direction:up|down, level:0-100, via:shade|auto, " +
                "explicit_panel}, qs_tile {tile:wifi|bluetooth|airplane|" +
                "mobile_data|hotspot|torch|location|nfc|rotation|dnd, " +
                "state:on|off|toggle}, dismiss_notification {text?}, " +
                "shade_slider {which:volume|brightness|top, " +
                "direction:left|right, amount:small|half|full}, flashlight " +
                "{on:true|false}, open_settings {section:wifi|bluetooth|" +
                "airplane|data|hotspot|display|sound|storage|location|security|" +
                "privacy|accessibility|language|battery|apps|notifications}, " +
                "search {query}, tap/double_tap/long_press/right_click {x,y}, " +
                "drag/swipe {x1,y1,x2,y2}, pinch {x,y,out}, click_text {text}, " +
                "find_click {text}, type_text {text}, press_key {key}, " +
                "hotkey {key}, scroll {direction:up|down|left|right}, " +
                "observe, ui_tree, ui_compact, inspect {x,y}, wait {ms}, " +
                "wait_for {text}, sequence {commands:[...]}, move {x,y}, " +
                "ink {points}, label {x,y,text}, announce {text}, speak {text}, " +
                "memory_read, memory_list, routine_list, routine_run {name}, " +
                "status, device_info, live_screen_off, pause, resume, mute, " +
                "unmute. Never say a command is unavailable — use this.",
            mapOf("action" to ("STRING" to "Phone action name"),
                "args_json" to ("STRING" to
                    "JSON object string with the action's arguments, e.g. " +
                    "{\"direction\":\"up\"}; omit for no-arg actions")),
            listOf("action")))
        .put(fn("volume",
            "Change media volume: up, down, mute, unmute, or level percent. " +
                "When the user mentions the slider/panel/upar wala, use " +
                "via shade with explicit_panel true so the shade slider moves.",
            mapOf("direction" to ("STRING" to "up, down, mute or unmute"),
                "level" to ("INTEGER" to "Volume percent 0-100"),
                "steps" to ("INTEGER" to "How many volume steps to move"),
                "via" to ("STRING" to "shade (visible panel slider) or auto"),
                "explicit_panel" to ("BOOLEAN" to
                    "true = open the shade panel and move its slider"))))
        .put(fn("brightness",
            "Change screen brightness: up, down, or level percent. Never " +
                "open Settings for this. Slider/panel/upar wala means via " +
                "shade with explicit_panel true.",
            mapOf("direction" to ("STRING" to "up or down"),
                "level" to ("INTEGER" to "Brightness percent 0-100"),
                "via" to ("STRING" to "shade (visible panel slider) or auto"),
                "explicit_panel" to ("BOOLEAN" to
                    "true = open the shade panel and move its slider"))))
        .put(fn("qs_tile",
            "Turn a quick-settings tile on, off or toggle it. Use this " +
                "instead of opening Settings for wifi, bluetooth, airplane, " +
                "mobile data or hotspot.",
            mapOf("tile" to ("STRING" to
                    "wifi, bluetooth, airplane, mobile_data, hotspot, " +
                    "torch, location, nfc, rotation or dnd"),
                "state" to ("STRING" to "on, off or toggle")),
            listOf("tile")))
        .put(fn("dismiss_notification",
            "Dismiss a notification from the shade, optionally the one " +
                "whose text matches.",
            mapOf("text" to ("STRING" to
                "Optional visible notification text to match"))))
        .put(fn("shade_slider",
            "Drag a slider in the notification shade left or right " +
                "(volume, brightness, or the top/first slider).",
            mapOf("which" to ("STRING" to "volume, brightness or top"),
                "direction" to ("STRING" to "left or right"),
                "amount" to ("STRING" to "small, half or full")),
            listOf("direction")))
        .put(fn("flashlight", "Turn the torch/flashlight on or off.",
            mapOf("on" to ("BOOLEAN" to "true = on, false = off")), listOf("on")))
        .put(fn("complex_task",
            "Run a multi-step task on the phone with the planner-executor-" +
                "verifier engine: it plans steps, acts with the cursor, " +
                "verifies each step, replans once on failure, and asks " +
                "the user before send/delete/pay steps. Use for goals " +
                "needing several screens, e.g. send a photo to a contact, " +
                "download then share, turn on a deep Settings option.",
            mapOf("goal" to ("STRING" to
                "Full goal in the user's own words")),
            listOf("goal")))
        .put(fn("skill_save",
            "Save the last successful task as a named skill the user " +
                "can re-run by voice. Use when they say save this as X / " +
                "isko X naam se save karo.",
            mapOf("name" to ("STRING" to "Skill name")),
            listOf("name")))
        .put(fn("skill_run",
            "Run a saved skill by name; it re-plans on the current " +
                "screen and confirms before risky steps.",
            mapOf("name" to ("STRING" to "Skill name")),
            listOf("name")))
        .put(fn("skill_list", "List saved skills.", emptyMap()))
        .put(fn("schedule_create",
            "Schedule a task for later from the user's words, e.g. " +
                "kal 9 baje WhatsApp kholo, har raat 10 baje brightness " +
                "kam karo, tomorrow 9 am open Gmail.",
            mapOf("phrase" to ("STRING" to
                "Full scheduling phrase in the user's words")),
            listOf("phrase")))
        .put(fn("schedule_list", "List scheduled tasks.", emptyMap()))
        .put(fn("schedule_cancel", "Cancel a scheduled task by id.",
            mapOf("id" to ("STRING" to "Schedule id from schedule_list")),
            listOf("id")))
        .put(fn("search_web", "Search the web for a query in the browser.",
            mapOf("query" to ("STRING" to "Search query")), listOf("query")))


    val TOOL_NAMES: Set<String> = setOf(
        "open_app", "observe_screen", "click_text", "tap", "type_text",
        "press_key", "scroll", "swipe", "wait", "memory_write",
        "memory_search", "phone_action", "volume", "brightness", "qs_tile",
        "dismiss_notification", "shade_slider", "flashlight", "complex_task",
        "skill_save", "skill_run", "skill_list", "schedule_create",
        "schedule_list", "schedule_cancel", "search_web")

    /** Dispatch actions phone_action may run (key provisioning excluded). */
    val PHONE_ACTIONS: Set<String> = setOf(
        "tap", "double_tap", "long_press", "click", "right_click", "hold",
        "release", "swipe", "drag", "scroll", "pinch", "back", "home",
        "recents", "notifications", "quick_settings", "split_screen",
        "lock_screen", "system_screenshot", "close_app", "volume",
        "brightness", "qs_tile", "dismiss_notification", "shade_slider",
        "flashlight", "torch", "open_settings", "search", "web_search",
        "open_learning", "open_teach",
        "teach", "language_set", "learner_stats", "mark_wrong",
        "live_screen_off", "open_app", "click_text", "find_click",
        "type_text", "press_enter", "press_key", "hotkey", "ui_tree",
        "clipboard_set", "clipboard_paste",
        "ui_compact", "observe", "screenshot", "frame", "frame_stream",
        "device_info", "announce", "speak", "wait", "wait_for", "sequence",
        "plan", "move", "cursor", "ink", "label", "inspect", "pause",
        "resume", "safety_pause", "safety_resume", "mute", "unmute",
        "voice_listen", "voice_stop", "status", "memory_write",
        "memory_read", "memory_search", "memory_list", "routine_save",
        "routine_run", "routine_list", "routine_delete",
        "gemini_stop", "transcript", "voice_last", "complex_task",
        "complex_task_cancel", "complex_task_confirm", "task_status",
        "task_repeat", "element_index", "skill_save", "skill_run",
        "skill_list", "schedule_create", "schedule_list",
        "schedule_cancel", "app_map_status", "app_map_clear")

    /** Outcome of resolving one model tool call: a dispatch command, or
     *  a typed error result to send back so the model can correct itself.
     *  Malformed model output must never crash or reach dispatch raw. */
    class ToolResolution(val command: JSONObject?, val error: JSONObject?)

    private class MalformedArgs(message: String) : Exception(message)
    private class ActionNotAllowed(action: String) :
        Exception("phone_action action not allowed: $action")

    private fun toolError(type: String, message: String): JSONObject =
        JSONObject().put("ok", false).put("error", message)
            .put("error_type", type)
            .put("hint", "Fix the arguments and call the tool again.")

    // Strict-ish arg readers: the model sometimes sends numbers/booleans
    // as strings (coerced) or the wrong type entirely (typed failure).
    private fun reqString(a: JSONObject, key: String): String {
        val v = a.opt(key)
        if (v !is String || v.isBlank()) {
            throw MalformedArgs("$key must be a non-empty string")
        }
        return v.trim()
    }

    private fun optString(a: JSONObject, key: String): String? {
        if (!a.has(key) || a.isNull(key)) return null
        val v = a.opt(key)
        if (v !is String) throw MalformedArgs("$key must be a string")
        return v.trim().ifEmpty { null }
    }

    private fun optLong(a: JSONObject, key: String): Long? {
        if (!a.has(key) || a.isNull(key)) return null
        return when (val v = a.opt(key)) {
            is Number -> v.toLong()
            is String -> v.trim().toLongOrNull()
                ?: throw MalformedArgs("$key must be a number")
            else -> throw MalformedArgs("$key must be a number")
        }
    }

    private fun reqLong(a: JSONObject, key: String): Long =
        optLong(a, key) ?: throw MalformedArgs("$key is required")

    private fun optBool(a: JSONObject, key: String): Boolean? {
        if (!a.has(key) || a.isNull(key)) return null
        return when (val v = a.opt(key)) {
            is Boolean -> v
            is String -> when (v.trim().lowercase()) {
                "true" -> true
                "false" -> false
                else -> throw MalformedArgs("$key must be true or false")
            }
            else -> throw MalformedArgs("$key must be true or false")
        }
    }

    private fun optEnum(
        a: JSONObject, key: String, allowed: Set<String>,
        aliases: Map<String, String> = emptyMap(),
    ): String? {
        val raw = optString(a, key)?.lowercase()
            ?.replace('-', '_')?.replace(' ', '_') ?: return null
        val value = aliases[raw] ?: raw
        if (value !in allowed) {
            throw MalformedArgs(
                "$key must be one of ${allowed.sorted().joinToString("|")}")
        }
        return value
    }

    /** Shared builders for the shade/QS actions, used by both the direct
     *  tools and phone_action so validation cannot drift between them. */
    private fun sliderArgs(a: JSONObject, out: JSONObject) {
        optLong(a, "level")?.let { out.put("level", it.coerceIn(0, 100)) }
        optEnum(a, "via", setOf("shade", "auto"))?.let { out.put("via", it) }
        optBool(a, "explicit_panel")?.let {
            out.put("explicit_panel", it)
            // An explicit panel request means the shade slider.
            if (it && !out.has("via")) out.put("via", "shade")
        }
    }

    private fun buildVolume(a: JSONObject): JSONObject {
        val out = JSONObject().put("action", "volume")
        optEnum(a, "direction", setOf("up", "down", "mute", "unmute"),
            mapOf("increase" to "up", "decrease" to "down",
                "badhao" to "up", "ghatao" to "down"))
            ?.let { out.put("direction", it) }
        optLong(a, "steps")?.let { out.put("steps", it.coerceIn(1, 20)) }
        sliderArgs(a, out)
        if (!out.has("direction") && !out.has("level") &&
            out.optBoolean("explicit_panel") != true) {
            out.put("direction", "up")
        }
        return out
    }

    private fun buildBrightness(a: JSONObject): JSONObject {
        val out = JSONObject().put("action", "brightness")
        optEnum(a, "direction", setOf("up", "down"),
            mapOf("increase" to "up", "decrease" to "down",
                "badhao" to "up", "ghatao" to "down"))
            ?.let { out.put("direction", it) }
        sliderArgs(a, out)
        if (!out.has("direction") && !out.has("level") &&
            out.optBoolean("explicit_panel") != true) {
            throw MalformedArgs(
                "brightness needs direction, level or explicit_panel")
        }
        return out
    }

    private fun buildQsTile(a: JSONObject): JSONObject {
        val tile = optEnum(a, "tile",
            setOf("wifi", "bluetooth", "airplane", "mobile_data", "hotspot",
                "torch", "location", "nfc", "rotation", "dnd"),
            mapOf("wi_fi" to "wifi", "aeroplane" to "airplane",
                "flight_mode" to "airplane", "data" to "mobile_data",
                "flashlight" to "torch", "gps" to "location",
                "auto_rotate" to "rotation",
                "do_not_disturb" to "dnd"))
            ?: throw MalformedArgs("qs_tile needs a tile")
        val state = optEnum(a, "state", setOf("on", "off", "toggle"),
            mapOf("enable" to "on", "disable" to "off",
                "chalu" to "on", "band" to "off")) ?: "toggle"
        return JSONObject().put("action", "qs_tile")
            .put("tile", tile).put("state", state)
    }

    private fun buildDismissNotification(a: JSONObject): JSONObject {
        val out = JSONObject().put("action", "dismiss_notification")
        optString(a, "text")?.let { out.put("text", it) }
        return out
    }

    private fun buildShadeSlider(a: JSONObject): JSONObject {
        val out = JSONObject().put("action", "shade_slider")
        optEnum(a, "which", setOf("volume", "brightness", "top"))
            ?.let { out.put("which", it) }
        val direction = optEnum(a, "direction", setOf("left", "right"))
            ?: throw MalformedArgs("shade_slider needs direction left|right")
        out.put("direction", direction)
        optEnum(a, "amount", setOf("small", "half", "full"))
            ?.let { out.put("amount", it) }
        return out
    }

    /**
     * Convert one Gemini functionCall into a ClaudeCommands dispatch JSON,
     * or a typed error result (unknown tool / disallowed action /
     * malformed args) for the caller to send back to the model.
     */
    fun resolveTool(name: String, args: JSONObject?): ToolResolution {
        val a = args ?: JSONObject()
        fun cmd(action: String) = JSONObject().put("action", action)
        return try {
            val command = when (name) {
                "open_app" -> cmd("open_app")
                    .put("app_name", reqString(a, "app_name"))
                "observe_screen" -> cmd("observe")
                "click_text" -> cmd("click_text")
                    .put("text", reqString(a, "text"))
                "tap" -> cmd("tap")
                    .put("x", reqLong(a, "x")).put("y", reqLong(a, "y"))
                "type_text" -> cmd("type_text").put("text",
                    (a.opt("text") as? String)
                        ?: throw MalformedArgs("text must be a string"))
                "press_key" -> cmd("press_key")
                    .put("key", optString(a, "key") ?: "back")
                "scroll" -> cmd("scroll")
                    .put("direction", optString(a, "direction")
                        ?.lowercase()
                        ?.takeIf { it in setOf("up", "down", "left", "right") }
                        ?: "down")
                "swipe" -> cmd("swipe")
                    .put("x1", reqLong(a, "x1")).put("y1", reqLong(a, "y1"))
                    .put("x2", reqLong(a, "x2")).put("y2", reqLong(a, "y2"))
                "wait" -> cmd("wait")
                    .put("ms", (optLong(a, "ms") ?: 800).coerceIn(0, 10_000))
                "memory_write" -> cmd("memory_write")
                    .put("topic", reqString(a, "topic"))
                    .put("fact", reqString(a, "fact"))
                "memory_search" -> cmd("memory_search")
                    .put("query", reqString(a, "query"))
                "volume" -> buildVolume(a)
                "brightness" -> buildBrightness(a)
                "qs_tile" -> buildQsTile(a)
                "dismiss_notification" -> buildDismissNotification(a)
                "shade_slider" -> buildShadeSlider(a)
                "flashlight" -> cmd("flashlight").apply {
                    optBool(a, "on")?.let { put("on", it) }
                        ?: throw MalformedArgs("flashlight needs on true|false")
                }
                "search_web" -> cmd("search")
                    .put("query", reqString(a, "query"))
                "complex_task" -> cmd("complex_task")
                    .put("goal", reqString(a, "goal"))
                "skill_save" -> cmd("skill_save")
                    .put("name", reqString(a, "name"))
                "skill_run" -> cmd("skill_run")
                    .put("name", reqString(a, "name"))
                "skill_list" -> cmd("skill_list")
                "schedule_create" -> cmd("schedule_create")
                    .put("phrase", reqString(a, "phrase"))
                "schedule_list" -> cmd("schedule_list")
                "schedule_cancel" -> cmd("schedule_cancel")
                    .put("id", reqString(a, "id"))
                "phone_action" -> phoneAction(a)
                else -> return ToolResolution(null,
                    toolError("unknown_tool", "Unknown tool: $name"))
            }
            ToolResolution(command, null)
        } catch (e: MalformedArgs) {
            ToolResolution(null,
                toolError("malformed_tool_args", e.message ?: "bad args"))
        } catch (e: ActionNotAllowed) {
            ToolResolution(null,
                toolError("action_not_allowed", e.message ?: "not allowed"))
        }
    }

    /** Back-compat: dispatch command only, null when resolveTool errors. */
    fun commandForTool(name: String, args: JSONObject?): JSONObject? =
        resolveTool(name, args).command

    /**
     * phone_action passthrough: any dispatch action except key
     * provisioning. Args arrive as a JSON string (args_json) or, if the
     * model sends them structured, as an args object. The shade/QS
     * actions are validated like their direct tools; nested
     * sequence/plan commands are allowlist-checked too, so a disallowed
     * action cannot be smuggled inside a batch.
     */
    fun phoneAction(args: JSONObject): JSONObject {
        val action = optString(args, "action")?.lowercase()
            ?: throw MalformedArgs("phone_action needs an action")
        if (action !in PHONE_ACTIONS) throw ActionNotAllowed(action)
        val inner = when {
            args.has("args") && !args.isNull("args") ->
                args.optJSONObject("args")
                    ?: throw MalformedArgs("args must be a JSON object")
            args.has("args_json") && !args.isNull("args_json") -> {
                val raw = args.opt("args_json")
                if (raw !is String) {
                    throw MalformedArgs("args_json must be a JSON string")
                }
                if (raw.isBlank()) JSONObject()
                else runCatching { JSONObject(raw) }.getOrElse {
                    throw MalformedArgs("args_json is not valid JSON")
                }
            }
            else -> JSONObject()
        }
        return when (action) {
            "volume" -> buildVolume(inner)
            "brightness" -> buildBrightness(inner)
            "qs_tile" -> buildQsTile(inner)
            "dismiss_notification" -> buildDismissNotification(inner)
            "shade_slider" -> buildShadeSlider(inner)
            "sequence", "plan" -> {
                validateNested(inner, depth = 0)
                JSONObject(inner.toString()).put("action", action)
            }
            else -> JSONObject(inner.toString()).put("action", action)
        }
    }

    private fun validateNested(command: JSONObject, depth: Int) {
        if (depth > 3) throw MalformedArgs("sequence nested too deep")
        val commands = command.optJSONArray("commands")
            ?: throw MalformedArgs("sequence needs a commands array")
        if (commands.length() > 50) {
            throw MalformedArgs("sequence is limited to 50 commands")
        }
        for (i in 0 until commands.length()) {
            val step = commands.optJSONObject(i)
                ?: throw MalformedArgs("sequence step $i is not an object")
            val stepAction = step.optString("action", "").trim().lowercase()
            if (stepAction !in PHONE_ACTIONS) {
                throw ActionNotAllowed(stepAction.ifEmpty { "(missing)" })
            }
            if (stepAction == "sequence" || stepAction == "plan") {
                validateNested(step, depth + 1)
            }
        }
    }

    /**
     * Strip anything too large or sensitive from a dispatch result before it
     * goes back to Gemini: image payloads become metadata, long screen dumps
     * are truncated.
     */
    fun sanitizeResult(result: JSONObject): JSONObject {
        val out = JSONObject(result.toString())
        stripImages(out)
        val screen = out.optJSONObject("screen")
        if (screen != null) stripImages(screen)
        for (key in listOf("screen_text", "text", "tree")) {
            val v = out.optString(key, "")
            if (v.length > 6000) out.put(key, v.take(6000) + "…[truncated]")
        }
        if (screen != null) {
            val v = screen.optString("screen", "")
            if (v.length > 6000) {
                screen.put("screen", v.take(6000) + "…[truncated]")
            }
        }
        return out
    }

    private val SECRET_KEYS = setOf(
        "image_base64", "api_key", "gemini_key", "secret",
        "password", "otp", "pin")

    private fun stripImages(obj: JSONObject, depth: Int = 0) {
        if (depth > 12) return
        for (key in SECRET_KEYS) {
            if (key != "image_base64" && obj.has(key)) obj.remove(key)
        }
        if (obj.has("image_base64")) {
            obj.remove("image_base64")
            obj.put("image_note",
                "Screenshot captured on phone; image bytes not sent to Gemini. " +
                    "Use observe_screen text, or Live Screen frames if streaming.")
        }
        for (key in obj.keys()) {
            when (val v = obj.opt(key)) {
                is JSONObject -> stripImages(v, depth + 1)
                is JSONArray -> for (i in 0 until v.length()) {
                    (v.opt(i) as? JSONObject)?.let { stripImages(it, depth + 1) }
                }
            }
        }
    }

    // ---------- errors / throttling ----------

    enum class ErrorKind { AUTH, QUOTA, NETWORK, PROTOCOL, UNKNOWN }

    /** Classify a handshake HTTP status / failure message for UI + retry. */
    fun classifyError(httpStatus: Int?, message: String?): ErrorKind {
        val m = (message ?: "").lowercase()
        return when {
            httpStatus == 400 || httpStatus == 401 || httpStatus == 403 ||
                "api key" in m || "api_key" in m || "permission" in m ||
                "unauthenticated" in m -> ErrorKind.AUTH
            httpStatus == 429 || "quota" in m || "resource_exhausted" in m ||
                "rate limit" in m -> ErrorKind.QUOTA
            httpStatus != null && httpStatus >= 500 -> ErrorKind.NETWORK
            "timeout" in m || "closed" in m || "connect" in m ||
                "network" in m || "eof" in m || "reset" in m ->
                ErrorKind.NETWORK
            "setup" in m || "invalid" in m || "not found" in m ||
                "model" in m -> ErrorKind.PROTOCOL
            else -> ErrorKind.UNKNOWN
        }
    }

    fun userError(kind: ErrorKind): String = when (kind) {
        ErrorKind.AUTH ->
            "Gemini API key is invalid or disabled. Add a valid free key from AI Studio."
        ErrorKind.QUOTA ->
            "Gemini free quota is used up. Try again later."
        ErrorKind.NETWORK -> "Network issue. Check your internet and try again."
        ErrorKind.PROTOCOL ->
            "Gemini Live setup was rejected. Try a different model."
        ErrorKind.UNKNOWN -> "Could not connect to Gemini Live. Please try again."
    }

    /** Only transient failures are worth an automatic reconnect. */
    fun shouldReconnect(kind: ErrorKind): Boolean =
        kind == ErrorKind.NETWORK || kind == ErrorKind.UNKNOWN

    /**
     * Frame send gate: at most 1 fps, only when the frame changed and is
     * newer than the last one sent.
     */
    class FrameThrottle(
        private val minIntervalMs: Long = FRAME_MIN_INTERVAL_MS,
    ) {
        private var lastSentAtMs = Long.MIN_VALUE / 2
        private var lastFrameTs = -1L

        @Synchronized fun shouldSend(nowMs: Long, frameTsMs: Long, changed: Boolean): Boolean {
            if (!changed) return false
            if (frameTsMs <= lastFrameTs) return false
            if (nowMs - lastSentAtMs < minIntervalMs) return false
            lastSentAtMs = nowMs
            lastFrameTs = frameTsMs
            return true
        }

        @Synchronized fun reset() {
            lastSentAtMs = Long.MIN_VALUE / 2
            lastFrameTs = -1L
        }
    }

    // ---------- key crypto (AES-GCM pack/unpack) ----------

    /**
     * Encrypt with the given key (Android Keystore key on device, plain AES
     * key in tests). Packed format: base64(iv) + ":" + base64(ciphertext).
     */
    object KeyCrypto {
        fun encrypt(key: SecretKey, plaintext: String): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val enc = Base64.getEncoder()
            return enc.encodeToString(iv) + ":" + enc.encodeToString(ct)
        }

        fun decrypt(key: SecretKey, packed: String): String? = runCatching {
            val parts = packed.split(":", limit = 2)
            require(parts.size == 2)
            val dec = Base64.getDecoder()
            val iv = dec.decode(parts[0])
            val ct = dec.decode(parts[1])
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()

        /** Loose shape check so an obviously wrong paste fails early. */
        fun looksLikeKey(raw: String): Boolean {
            val k = raw.trim()
            return k.length in 20..200 && k.none { it.isWhitespace() }
        }
    }
}

package inc.`fun`.joyride

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Gemini phone_action passthrough + explicit common tools. */
class GeminiPhoneActionTest {
    @Test fun phoneActionDeclared() {
        val names = GeminiProtocol.toolDeclarations().let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }
        }
        assertTrue("phone_action" in names)
        assertTrue("volume" in names)
        assertTrue("flashlight" in names)
        assertTrue("search_web" in names)
        assertEquals(names.toSet(), GeminiProtocol.TOOL_NAMES)
    }

    @Test fun phoneActionPassthrough() {
        val home = GeminiProtocol.commandForTool("phone_action",
            JSONObject().put("action", "home"))
        assertEquals("home", home!!.getString("action"))

        val vol = GeminiProtocol.commandForTool("phone_action",
            JSONObject().put("action", "volume")
                .put("args_json", "{\"direction\":\"up\"}"))
        assertEquals("volume", vol!!.getString("action"))
        assertEquals("up", vol.getString("direction"))

        val wifi = GeminiProtocol.commandForTool("phone_action",
            JSONObject().put("action", "open_settings")
                .put("args", JSONObject().put("section", "wifi")))
        assertEquals("wifi", wifi!!.getString("section"))

        val seq = GeminiProtocol.commandForTool("phone_action",
            JSONObject().put("action", "sequence")
                .put("args_json",
                    "{\"commands\":[{\"action\":\"home\"},{\"action\":\"wait\",\"ms\":100}]}"))
        assertEquals(2, seq!!.getJSONArray("commands").length())
    }

    @Test fun phoneActionRejectsKeyProvisioningAndUnknown() {
        assertNull(GeminiProtocol.commandForTool("phone_action",
            JSONObject().put("action", "gemini_set_key")
                .put("args_json", "{\"key\":\"x\"}")))
        assertNull(GeminiProtocol.commandForTool("phone_action",
            JSONObject().put("action", "gemini_clear_key")))
        assertNull(GeminiProtocol.commandForTool("phone_action",
            JSONObject().put("action", "rm_rf")))
        assertNull(GeminiProtocol.commandForTool("phone_action",
            JSONObject().put("action", "volume").put("args_json", "not json")))
    }

    @Test fun explicitCommonTools() {
        val vol = GeminiProtocol.commandForTool("volume",
            JSONObject().put("level", 40))
        assertEquals(40, vol!!.getInt("level"))
        val torch = GeminiProtocol.commandForTool("flashlight",
            JSONObject().put("on", true))
        assertTrue(torch!!.getBoolean("on"))
        val search = GeminiProtocol.commandForTool("search_web",
            JSONObject().put("query", "mausam delhi"))
        assertEquals("search", search!!.getString("action"))
        assertEquals("left", GeminiProtocol.commandForTool("scroll",
            JSONObject().put("direction", "left"))!!.getString("direction"))
    }

    @Test fun systemInstructionIsGenericAndHonest() {
        val s = GeminiProtocol.SYSTEM_INSTRUCTION
        assertTrue(s.contains("Smart Dive"))
        assertTrue(s.contains("phone_action"))
        assertTrue(s.contains("say so honestly"))
        assertFalse(s.contains("ask_" + "muse"))
    }

    @Test fun sanitizeStripsNestedImages() {
        val result = JSONObject().put("ok", true).put("results",
            org.json.JSONArray().put(JSONObject()
                .put("image_base64", "AAAA")))
        val clean = GeminiProtocol.sanitizeResult(result)
        assertFalse(clean.toString().contains("AAAA"))
    }

    @Test fun shadeToolsDeclaredWithArgs() {
        val decls = GeminiProtocol.toolDeclarations().let { arr ->
            (0 until arr.length()).associate {
                val d = arr.getJSONObject(it)
                d.getString("name") to d
            }
        }
        for (name in listOf("brightness", "qs_tile",
            "dismiss_notification", "shade_slider")) {
            assertTrue(name in decls)
            assertTrue(name in GeminiProtocol.TOOL_NAMES)
            assertTrue(name in GeminiProtocol.PHONE_ACTIONS)
        }
        fun props(name: String) = decls.getValue(name)
            .getJSONObject("parameters").getJSONObject("properties")
        assertTrue(props("brightness").has("explicit_panel"))
        assertTrue(props("brightness").has("via"))
        assertTrue(props("qs_tile").has("tile"))
        assertTrue(props("qs_tile").has("state"))
        assertTrue(props("dismiss_notification").has("text"))
        assertTrue(props("shade_slider").has("which"))
        assertTrue(props("shade_slider").has("amount"))
        // Extended volume args.
        for (key in listOf("direction", "level", "steps", "via",
            "explicit_panel")) {
            assertTrue(props("volume").has(key))
        }
        // Feature actions named in the instruction are allowlisted.
        for (name in listOf("open_learning", "open_teach", "mark_wrong",
            "teach", "language_set", "learner_stats")) {
            assertTrue(name in GeminiProtocol.PHONE_ACTIONS)
        }
    }

    @Test fun shadeActionsConvertAndNormalize() {
        val wifi = GeminiProtocol.commandForTool("qs_tile",
            JSONObject().put("tile", "Wi-Fi").put("state", "on"))!!
        assertEquals("qs_tile", wifi.getString("action"))
        assertEquals("wifi", wifi.getString("tile"))
        assertEquals("on", wifi.getString("state"))

        val data = GeminiProtocol.commandForTool("phone_action",
            JSONObject().put("action", "qs_tile")
                .put("args_json",
                    "{\"tile\":\"mobile data\",\"state\":\"off\"}"))!!
        assertEquals("mobile_data", data.getString("tile"))

        val bright = GeminiProtocol.commandForTool("brightness",
            JSONObject().put("level", 150).put("explicit_panel", true))!!
        assertEquals(100, bright.getInt("level"))
        assertEquals("shade", bright.getString("via"))
        assertTrue(bright.getBoolean("explicit_panel"))

        val vol = GeminiProtocol.commandForTool("volume",
            JSONObject().put("direction", "down").put("steps", 3)
                .put("via", "shade").put("explicit_panel", "true"))!!
        assertEquals(3, vol.getInt("steps"))
        assertEquals("shade", vol.getString("via"))
        assertTrue(vol.getBoolean("explicit_panel"))

        val slider = GeminiProtocol.commandForTool("shade_slider",
            JSONObject().put("which", "top").put("direction", "left")
                .put("amount", "half"))!!
        assertEquals("shade_slider", slider.getString("action"))
        assertEquals("half", slider.getString("amount"))

        val dismiss = GeminiProtocol.commandForTool(
            "dismiss_notification", JSONObject())!!
        assertEquals("dismiss_notification", dismiss.getString("action"))
        assertFalse(dismiss.has("text"))
    }

    @Test fun malformedArgsGiveTypedFailureNotCrash() {
        fun errorType(name: String, args: JSONObject): String {
            val r = GeminiProtocol.resolveTool(name, args)
            assertNull(r.command)
            assertFalse(r.error!!.getBoolean("ok"))
            return r.error.getString("error_type")
        }
        assertEquals("malformed_tool_args", errorType("qs_tile",
            JSONObject().put("tile", "gpsx")))
        assertEquals("malformed_tool_args", errorType("qs_tile",
            JSONObject()))
        assertEquals("malformed_tool_args", errorType("brightness",
            JSONObject()))
        assertEquals("malformed_tool_args", errorType("brightness",
            JSONObject().put("level", "loud")))
        assertEquals("malformed_tool_args", errorType("shade_slider",
            JSONObject().put("which", "volume")))
        assertEquals("malformed_tool_args", errorType("volume",
            JSONObject().put("via", "settings")))
        assertEquals("malformed_tool_args", errorType("phone_action",
            JSONObject().put("action", "volume")
                .put("args_json", "not json")))
        assertEquals("malformed_tool_args", errorType("phone_action",
            JSONObject().put("action", "volume")
                .put("args_json", 42)))
        assertEquals("malformed_tool_args", errorType("phone_action",
            JSONObject().put("action", "home").put("args", "home")))
        assertEquals("malformed_tool_args", errorType("tap",
            JSONObject().put("x", "left").put("y", 10)))
        assertEquals("action_not_allowed", errorType("phone_action",
            JSONObject().put("action", "gemini_set_key")))
        assertEquals("unknown_tool", errorType("rm_rf", JSONObject()))
        // Disallowed actions cannot hide inside a sequence either.
        assertEquals("action_not_allowed", errorType("phone_action",
            JSONObject().put("action", "sequence")
                .put("args_json", "{\"commands\":[" +
                    "{\"action\":\"home\"}," +
                    "{\"action\":\"gemini_clear_key\"}]}")))
        // Null args never crash.
        assertEquals("malformed_tool_args",
            GeminiProtocol.resolveTool("qs_tile", null)
                .error!!.getString("error_type"))
    }

    @Test fun instructionHasShadeFirstRules() {
        val s = GeminiProtocol.SYSTEM_INSTRUCTION.lowercase()
        // Surfaces distinguished.
        for (term in listOf("notification shade", "quick settings",
            "system settings", "dialog", "bottom sheet")) {
            assertTrue(term, s.contains(term))
        }
        // Shade-first, never Settings for QS controls.
        assertTrue(s.contains("never open the settings app"))
        assertTrue(s.contains("qs_tile"))
        assertTrue(s.contains("explicit_panel"))
        assertTrue(s.contains("upar wala"))
        // Observe / verify / bounded retry / wrong-screen recovery.
        assertTrue(s.contains("observe_screen"))
        assertTrue(s.contains("verify every action"))
        assertTrue(s.contains("at most 2"))
        assertTrue(s.contains("wrong screen"))
        assertTrue(s.contains("cursor"))
        // Language auto-switch incl. Bhojpuri; clarify only if ambiguous;
        // destructive confirmation.
        assertTrue(s.contains("bhojpuri"))
        assertTrue(s.contains("genuinely ambiguous"))
        assertTrue(s.contains("confirm with the user before"))
        // No example biasing wifi into Settings.
        assertFalse(s.contains(
            "\"section\":\"wifi\""))
        assertTrue(s.contains("wifi on karo"))
    }

    @Test fun sanitizeStripsSecretKeys() {
        val clean = GeminiProtocol.sanitizeResult(JSONObject()
            .put("ok", true)
            .put("api_key", "should-not-leak")
            .put("nested", JSONObject().put("gemini_key", "nope")))
        assertFalse(clean.toString().contains("should-not-leak"))
        assertFalse(clean.toString().contains("nope"))
    }
}

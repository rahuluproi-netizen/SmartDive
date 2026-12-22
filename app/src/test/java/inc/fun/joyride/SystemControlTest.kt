package inc.`fun`.joyride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shade/QS planning: disambiguation, slider math, tile/element scoring. */
class SystemControlTest {
    private fun node(
        text: String = "", desc: String = "", cls: String = "",
        id: String = "", bounds: SystemControl.Bounds =
            SystemControl.Bounds(0, 0, 400, 80),
        clickable: Boolean = false, checkable: Boolean = false,
        checked: Boolean = false, range: Float? = null,
        rangeMax: Float = 100f,
    ) = SystemControl.NodeSnap(text, desc, cls, id, bounds, clickable,
        checkable, checked, true, true, range, 0f, rangeMax)

    @Test fun shadeVersusSettingsDisambiguation() {
        val qs = listOf(
            node(desc = "Brightness", cls = "android.widget.SeekBar",
                id = "com.android.systemui:id/brightness_slider", range = 50f),
            node(text = "Wi-Fi", clickable = true, checkable = true, checked = true),
        )
        assertEquals(SystemControl.ScreenKind.QUICK_SETTINGS,
            SystemControl.screenKind("com.android.systemui", qs))
        assertEquals(SystemControl.ScreenKind.SETTINGS,
            SystemControl.screenKind("com.android.settings", qs))
        val shade = listOf(node(id = "com.android.systemui:id/notification_stack_scroller"),
            node(text = "WhatsApp message"))
        assertEquals(SystemControl.ScreenKind.SHADE,
            SystemControl.screenKind("com.android.systemui", shade))
        assertEquals(SystemControl.ScreenKind.APP,
            SystemControl.screenKind("com.whatsapp", shade))
        assertTrue(SystemControl.isPanel(SystemControl.ScreenKind.SHADE))
        assertFalse(SystemControl.isPanel(SystemControl.ScreenKind.SETTINGS))
    }

    @Test fun volumeSliderTargetingBeatsBrightness() {
        val nodes = listOf(
            node(desc = "Brightness", cls = "SeekBar", range = 50f,
                bounds = SystemControl.Bounds(40, 200, 1000, 260)),
            node(desc = "Media volume", cls = "SeekBar", range = 30f,
                bounds = SystemControl.Bounds(40, 320, 1000, 380)),
        )
        assertEquals(1, SystemControl.bestSlider(nodes, "volume"))
        assertEquals(0, SystemControl.bestSlider(nodes, "brightness"))
        assertEquals(0, SystemControl.bestSlider(nodes, "top"))
        assertEquals(-1, SystemControl.bestSlider(
            listOf(node(text = "Wi-Fi")), "volume"))
    }

    @Test fun sliderMathFromRealBounds() {
        val bounds = SystemControl.Bounds(100, 200, 1100, 260)
        assertEquals(100 + 18, SystemControl.sliderX(bounds, 0f, 18))
        assertEquals(1100 - 18, SystemControl.sliderX(bounds, 1f, 18))
        val mid = SystemControl.sliderX(bounds, 0.5f, 18)
        assertTrue(mid in 590..610)
        // Out-of-range fractions clamp onto the track, never past it.
        assertEquals(SystemControl.sliderX(bounds, 1f, 18),
            SystemControl.sliderX(bounds, 4f, 18))
        assertEquals(0.3f, SystemControl.sliderFraction(
            node(range = 30f))!!, 0.001f)
        assertNull(SystemControl.sliderFraction(node()))
    }

    @Test fun targetFractionDirectionsAndAmounts() {
        assertEquals(0.5f, SystemControl.targetFraction(0.9f, "down", null, "half"), 0.001f)
        assertEquals(0.5f, SystemControl.targetFraction(0.9f, null, 50, null), 0.001f)
        assertTrue(SystemControl.targetFraction(0.5f, "left", null, "small") < 0.5f)
        assertTrue(SystemControl.targetFraction(0.5f, "right", null, "small") > 0.5f)
        assertEquals(1f, SystemControl.targetFraction(0.95f, "up", null, null), 0.001f)
        assertEquals(0f, SystemControl.targetFraction(0.05f, "down", null, null), 0.001f)
    }

    @Test fun tileIdentificationAndState() {
        val nodes = listOf(
            node(text = "Bluetooth", clickable = true, checkable = true),
            node(text = "Wi-Fi, On", clickable = true, checkable = true, checked = true),
            node(text = "Torch", clickable = true),
        )
        assertEquals(1, SystemControl.bestTile(nodes, "wifi"))
        assertEquals(0, SystemControl.bestTile(nodes, "bluetooth"))
        assertEquals(-1, SystemControl.bestTile(nodes, "hotspot"))
        assertEquals(true, SystemControl.tileState(nodes[1]))
        assertEquals(false, SystemControl.tileState(nodes[0]))
        assertEquals(true, SystemControl.tileState(node(desc = "Wi-Fi, On")))
        assertEquals(false, SystemControl.tileState(node(desc = "Bluetooth Off")))
        assertNull(SystemControl.tileState(node(text = "Torch")))
    }

    @Test fun elementScoringPrefersClickableExact() {
        val nodes = listOf(
            node(text = "Send money"),
            node(text = "Send", clickable = true),
            node(text = "Cancel", clickable = true),
        )
        assertEquals(1, SystemControl.bestElement(nodes, "send"))
        assertEquals(-1, SystemControl.bestElement(nodes, "delete account"))
    }

    @Test fun retryAndVerificationPolicy() {
        assertTrue(SystemControl.shouldRetry(1, 2, destructive = false))
        assertFalse(SystemControl.shouldRetry(2, 2, destructive = false))
        assertFalse(SystemControl.shouldRetry(1, 5, destructive = true))
        assertTrue(SystemControl.levelMoved(10, 8, 5))
        assertFalse(SystemControl.levelMoved(10, 12, 5))
        assertTrue(SystemControl.levelMoved(10, 5, 5))
    }

    @Test fun rotationScalingClamps() {
        val (x, y) = SystemControl.scalePoint(540f, 1200f, 1080, 2400, 2400, 1080)
        assertEquals(1200f, x, 0.01f)
        assertEquals(540f, y, 0.01f)
        val (cx, cy) = SystemControl.scalePoint(9999f, 9999f, 1080, 2400, 800, 600)
        assertTrue(cx < 800 && cy < 600)
    }

    // One UI QS screenshot layout: vertical pill sliders (volume left,
    // brightness next), icon-only round tiles, no labels/range info.
    private fun oneUiQs() = listOf(
        node(bounds = SystemControl.Bounds(60, 300, 245, 700),
            clickable = true),                       // volume pill
        node(bounds = SystemControl.Bounds(310, 300, 495, 700),
            clickable = true),                       // brightness pill
        node(bounds = SystemControl.Bounds(560, 300, 1040, 700),
            clickable = true),                       // media card
        node(id = "com.android.systemui:id/wifi_tile",
            bounds = SystemControl.Bounds(850, 760, 1010, 920),
            clickable = true, checkable = true, checked = true),
        node(id = "com.android.systemui:id/bt_tile",
            bounds = SystemControl.Bounds(690, 760, 850, 920),
            clickable = true, checkable = true, checked = true),
        node(bounds = SystemControl.Bounds(60, 960, 245, 1145),
            clickable = true),
        node(bounds = SystemControl.Bounds(310, 960, 495, 1145),
            clickable = true),
        node(bounds = SystemControl.Bounds(560, 960, 745, 1145),
            clickable = true),
        node(bounds = SystemControl.Bounds(810, 960, 995, 1145),
            clickable = true),
    )

    @Test fun oneUiVerticalPillsIdentifiedPositionally() {
        val nodes = oneUiQs()
        assertEquals(0, SystemControl.bestSlider(nodes, "volume"))
        assertEquals(1, SystemControl.bestSlider(nodes, "brightness"))
        assertEquals(0, SystemControl.bestSlider(nodes, "top"))
        assertTrue(SystemControl.isVerticalPill(nodes[0]))
        assertFalse(SystemControl.isVerticalPill(nodes[2]))
        assertEquals(SystemControl.ScreenKind.QUICK_SETTINGS,
            SystemControl.screenKind("com.android.systemui", nodes))
    }

    @Test fun verticalSliderMathUpIsIncrease() {
        val pill = SystemControl.Bounds(60, 300, 245, 700)
        assertEquals(700 - 18, SystemControl.sliderY(pill, 0f, 18))
        assertEquals(300 + 18, SystemControl.sliderY(pill, 1f, 18))
        assertTrue(SystemControl.sliderY(pill, 0.9f, 18) <
            SystemControl.sliderY(pill, 0.1f, 18))
        assertEquals(SystemControl.sliderY(pill, 1f, 18),
            SystemControl.sliderY(pill, 4f, 18))
    }

    @Test fun labeledVerticalPillBeatsPositional() {
        val nodes = listOf(
            node(desc = "Brightness", bounds =
                SystemControl.Bounds(60, 300, 245, 700), clickable = true),
            node(desc = "Media volume", bounds =
                SystemControl.Bounds(310, 300, 495, 700), clickable = true),
        )
        assertEquals(1, SystemControl.bestSlider(nodes, "volume"))
        assertEquals(0, SystemControl.bestSlider(nodes, "brightness"))
    }

    @Test fun iconOnlyTileMatchedByViewIdAndStateDesc() {
        val nodes = oneUiQs()
        assertEquals(3, SystemControl.bestTile(nodes, "wifi"))
        assertEquals(4, SystemControl.bestTile(nodes, "bluetooth"))
        val stated = SystemControl.NodeSnap(
            bounds = SystemControl.Bounds(0, 0, 160, 160),
            clickable = true, stateDesc = "Wi-Fi, On")
        assertEquals(true, SystemControl.tileState(stated))
        assertTrue(SystemControl.tileScore(stated, "wifi") >= 60)
    }

    @Test fun guardAllowsShadeBlocksSensitive() {
        assertTrue(SystemControl.systemUiAllowed(
            hasPanelControls = true, hasPasswordField = false,
            blockedPackage = false))
        assertFalse(SystemControl.systemUiAllowed(
            hasPanelControls = true, hasPasswordField = true,
            blockedPackage = false))
        assertFalse(SystemControl.systemUiAllowed(
            hasPanelControls = true, hasPasswordField = false,
            blockedPackage = true))
        assertFalse(SystemControl.systemUiAllowed(
            hasPanelControls = false, hasPasswordField = false,
            blockedPackage = false))
    }
}

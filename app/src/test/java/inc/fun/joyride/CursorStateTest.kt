package inc.`fun`.joyride

import org.junit.Assert.*
import org.junit.Test

class CursorStateTest {
    @Test fun clampsToScreenBounds() {
        assertEquals(0f, CursorBus.clamp(-50f, 1080), 0.01f)
        assertEquals(1079f, CursorBus.clamp(5000f, 1080), 0.01f)
        val (x, y) = CursorBus.clampPoint(-10f, 99999f, 1080, 2340)
        assertEquals(0f, x, 0.01f)
        assertEquals(2339f, y, 0.01f)
    }

    @Test fun scalesAcrossScreenSizes() {
        // Centre of 1080x2340 stays centre on 1440x3120 and on rotation.
        val (x, y) = CursorBus.scalePoint(540f, 1170f, 1080, 2340, 1440, 3120)
        assertEquals(720f, x, 1f)
        assertEquals(1560f, y, 1f)
        val (rx, ry) = CursorBus.scalePoint(540f, 1170f, 1080, 2340, 2340, 1080)
        assertEquals(1170f, rx, 1f)
        assertEquals(540f, ry, 1f)
        // Out-of-range input is clamped after scaling.
        val (cx, _) = CursorBus.scalePoint(99999f, 0f, 1080, 2340, 720, 1280)
        assertEquals(719f, cx, 0.01f)
    }

    @Test fun dockStaysOnScreen() {
        val (x, y) = CursorBus.dockPoint(1080, 2340, 80f)
        assertTrue(x in 0f..1079f)
        assertTrue(y in 0f..2339f)
        assertTrue(x > 900f) // right edge
    }

    @Test fun stateTransitionsSettle() {
        assertTrue(CursorBus.canTransition(CursorMode.IDLE, CursorMode.ACTING))
        assertTrue(CursorBus.canTransition(CursorMode.ACTING, CursorMode.SUCCESS))
        assertTrue(CursorBus.canTransition(CursorMode.ACTING, CursorMode.ERROR))
        assertTrue(CursorBus.canTransition(CursorMode.SUCCESS, CursorMode.IDLE))
        assertTrue(CursorBus.canTransition(CursorMode.ERROR, CursorMode.IDLE))
        assertTrue(CursorBus.canTransition(CursorMode.IDLE, CursorMode.LISTENING))
        assertTrue(CursorBus.canTransition(CursorMode.THINKING, CursorMode.DRAGGING))
        assertTrue(CursorBus.canTransition(CursorMode.SAFETY, CursorMode.IDLE))
        assertFalse(CursorBus.canTransition(CursorMode.SAFETY, CursorMode.ACTING))
        assertTrue(CursorBus.canTransition(CursorMode.IDLE, CursorMode.HIDDEN))
    }

    @Test fun busTracksPositionModeAndPress() {
        CursorBus.reset()
        assertEquals(CursorMode.HIDDEN, CursorBus.mode)
        CursorBus.update(mode = CursorMode.ACTING, x = 100f, y = 200f,
            label = "Chrome", press = true)
        assertEquals(CursorMode.ACTING, CursorBus.mode)
        assertEquals(100f, CursorBus.x, 0.01f)
        assertEquals("Chrome", CursorBus.label)
        val seq = CursorBus.pressSeq
        CursorBus.update(mode = CursorMode.SUCCESS)
        assertEquals(seq, CursorBus.pressSeq) // no phantom press
        CursorBus.reset()
    }

    @Test fun dragPathInterpolatesEndpoints() {
        val pts = CursorBus.dragPath(0f, 0f, 100f, 200f, 4)
        assertEquals(5, pts.size)
        assertEquals(0f, pts.first().first, 0.01f)
        assertEquals(100f, pts.last().first, 0.01f)
        assertEquals(200f, pts.last().second, 0.01f)
        assertEquals(50f, pts[2].first, 0.01f)
        // Monotonic along the path.
        for (i in 1 until pts.size) assertTrue(pts[i].first >= pts[i - 1].first)
    }

    @Test fun travelTimeBoundedAndDistanceAware() {
        val near = CursorBus.travelFor(10f, 2.625f)
        val far = CursorBus.travelFor(2000f, 2.625f)
        assertTrue(near in 220..420)
        assertTrue(far in 220..420)
        assertTrue(far > near)
    }

}

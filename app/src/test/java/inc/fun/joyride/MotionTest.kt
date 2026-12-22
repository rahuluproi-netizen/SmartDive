package inc.`fun`.joyride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
    @Test fun springSettlesAtTarget() {
        val s = Spring(0f, 100f, stiffness = 90f, dampingRatio = 0.62f)
        repeat(300) { s.step(0.016f) }
        assertEquals(100f, s.value, 0.01f)
        assertTrue(s.settled)
    }

    @Test fun springOvershootsWhenUnderdamped() {
        val s = Spring(0f, 100f, stiffness = 90f, dampingRatio = 0.62f)
        var max = 0f
        repeat(120) { s.step(0.016f); if (s.value > max) max = s.value }
        assertTrue("expected overshoot, max=$max", max > 100f)
    }

    @Test fun springRetargetCarriesVelocity() {
        val s = Spring(0f, 100f)
        repeat(10) { s.step(0.016f) }
        val v = s.velocity
        assertTrue(v > 0f)
        s.retarget(0f)
        assertEquals(v, s.velocity, 0.0001f)
        repeat(400) { s.step(0.016f) }
        assertEquals(0f, s.value, 0.01f)
    }

    @Test fun openingTimelinePhases() {
        assertEquals(OpeningTimeline.Phase.DROP,
            OpeningTimeline.phaseAt(0, false))
        assertEquals(OpeningTimeline.Phase.LAND,
            OpeningTimeline.phaseAt(OpeningTimeline.DROP_MS + 10, false))
        assertEquals(OpeningTimeline.Phase.HOP,
            OpeningTimeline.phaseAt(OpeningTimeline.DROP_MS +
                OpeningTimeline.LAND_MS + 10, false))
        assertEquals(OpeningTimeline.Phase.DONE,
            OpeningTimeline.phaseAt(OpeningTimeline.TOTAL_MS + 1, false))
        assertTrue(OpeningTimeline.TOTAL_MS in 900..1200)
    }

    @Test fun reducedMotionSkipsOpeningAndStagger() {
        assertEquals(OpeningTimeline.Phase.DONE,
            OpeningTimeline.phaseAt(0, true))
        assertEquals(0L, OpeningTimeline.staggerDelayMs(5, true))
        assertTrue(OpeningTimeline.staggerDelayMs(3, false) in 1..270)
        assertEquals(270L, OpeningTimeline.staggerDelayMs(50, false))
    }

    @Test fun squashDipsDuringLandOnly() {
        assertEquals(1f, OpeningTimeline.squashAt(0), 0.001f)
        val mid = OpeningTimeline.squashAt(
            OpeningTimeline.DROP_MS + OpeningTimeline.LAND_MS / 2)
        assertTrue(mid < 0.85f)
        assertEquals(1f, OpeningTimeline.squashAt(
            OpeningTimeline.TOTAL_MS), 0.001f)
    }

    @Test fun paramsKindMatchesParentType() {
        // Regression: modeRow (child of FrameLayout) carried
        // LinearLayout.LayoutParams -> ClassCastException in onMeasure.
        assertEquals(ParamsKind.FRAME, ParamsKind.forParent(true, false))
        assertEquals(ParamsKind.LINEAR, ParamsKind.forParent(false, true))
        assertEquals(ParamsKind.GENERIC, ParamsKind.forParent(false, false))
    }
}

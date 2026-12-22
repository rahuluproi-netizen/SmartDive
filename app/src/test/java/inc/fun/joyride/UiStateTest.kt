package inc.`fun`.joyride

import org.junit.Assert.assertEquals
import org.junit.Test

class UiStateTest {
    @Test fun pillReadyAndControlsOff() {
        assertEquals(Ui.GREEN to "Ready",
            Ui.pillState(false, false, false, true, 0))
        assertEquals(Ui.AMBER to "Controls off",
            Ui.pillState(false, false, false, false, 0))
    }

    @Test fun pillLiveShowsRemaining() {
        assertEquals(Ui.GREEN to "Live 59:32",
            Ui.pillState(true, true, false, true, 59L * 60 * 1000 + 32_000))
        assertEquals(Ui.GREEN to "Session 0:01",
            Ui.pillState(true, false, false, true, 1000))
    }

    @Test fun pillErrorWins() {
        assertEquals(Ui.RED to "Error",
            Ui.pillState(true, true, true, true, 1000))
    }

    @Test fun mmssHandlesSixtyMinutes() {
        assertEquals("60:00", Ui.mmss(60L * 60 * 1000))
        assertEquals("0:00", Ui.mmss(-5))
    }

    @Test fun designTokensAreMinimalPalette() {
        assertEquals(0xff0d0d0d.toInt(), Ui.BG)
        assertEquals(0xff161616.toInt(), Ui.SURFACE)
        assertEquals(0xff1f1f1f.toInt(), Ui.SURFACE_HIGH)
        assertEquals(0xff8e8ea0.toInt(), Ui.SUB)
        assertEquals(0xff2a2a2a.toInt(), Ui.BORDER)
        assertEquals(0xff22c55e.toInt(), Ui.GREEN)
        assertEquals(0xfff59e0b.toInt(), Ui.AMBER)
        assertEquals(0xffef4444.toInt(), Ui.RED)
    }
}

package inc.`fun`.joyride

import org.junit.Assert.*
import org.junit.Test

class TextEntryLogicTest {

    @Test fun terminalFocusFallsBackToClipboardPaste() {
        // Termux: focused custom view, no editable node.
        assertEquals(
            listOf(TextEntryLogic.Route.EDITOR,
                TextEntryLogic.Route.CLIPBOARD_PASTE),
            TextEntryLogic.plan(focusIsPassword = false,
                hasFocusCandidate = true, hasEditableNode = false))
    }

    @Test fun editableNodeAddsSetTextLast() {
        assertEquals(
            listOf(TextEntryLogic.Route.EDITOR,
                TextEntryLogic.Route.CLIPBOARD_PASTE,
                TextEntryLogic.Route.SET_TEXT),
            TextEntryLogic.plan(focusIsPassword = false,
                hasFocusCandidate = true, hasEditableNode = true))
        // No focus but an editable node exists: paste then set-text.
        assertEquals(
            listOf(TextEntryLogic.Route.EDITOR,
                TextEntryLogic.Route.CLIPBOARD_PASTE,
                TextEntryLogic.Route.SET_TEXT),
            TextEntryLogic.plan(focusIsPassword = false,
                hasFocusCandidate = false, hasEditableNode = true))
    }

    @Test fun noCandidateMeansEditorOnly() {
        assertEquals(listOf(TextEntryLogic.Route.EDITOR),
            TextEntryLogic.plan(focusIsPassword = false,
                hasFocusCandidate = false, hasEditableNode = false))
    }

    @Test fun passwordFocusBlocksEveryRoute() {
        assertTrue(TextEntryLogic.plan(focusIsPassword = true,
            hasFocusCandidate = true, hasEditableNode = true).isEmpty())
        assertTrue(TextEntryLogic.enterPlan(focusIsPassword = true,
            hasFocusCandidate = true).isEmpty())
    }

    @Test fun enterFallsBackToClipboardNewline() {
        assertEquals(listOf("ime_enter", "editor", "clipboard_paste"),
            TextEntryLogic.enterPlan(focusIsPassword = false,
                hasFocusCandidate = true))
        assertEquals(listOf("ime_enter", "editor"),
            TextEntryLogic.enterPlan(focusIsPassword = false,
                hasFocusCandidate = false))
    }

    @Test fun clipboardRestoreOnlyWhenPreviousReadable() {
        assertTrue(TextEntryLogic.shouldRestoreClipboard(
            previousReadable = true, pasteAttempted = true))
        assertFalse(TextEntryLogic.shouldRestoreClipboard(
            previousReadable = false, pasteAttempted = true))
        assertFalse(TextEntryLogic.shouldRestoreClipboard(
            previousReadable = true, pasteAttempted = false))
    }

    @Test fun clipboardLengthCap() {
        assertTrue(TextEntryLogic.clipboardAcceptable(0))
        assertTrue(TextEntryLogic.clipboardAcceptable(
            TextEntryLogic.MAX_CLIPBOARD_CHARS))
        assertFalse(TextEntryLogic.clipboardAcceptable(
            TextEntryLogic.MAX_CLIPBOARD_CHARS + 1))
        assertFalse(TextEntryLogic.clipboardAcceptable(-1))
    }

    @Test fun traversalBudgetCapsVisitedNodes() {
        var now = 0L
        val budget = TraversalBudget(3, 10_000) { now }
        assertTrue(budget.tryVisit())
        assertTrue(budget.tryVisit())
        assertTrue(budget.tryVisit())
        assertFalse(budget.tryVisit())
        assertTrue(budget.truncated)
        assertEquals(3, budget.visited)
    }

    @Test fun traversalBudgetCapsWallTime() {
        var now = 1_000L
        val budget = TraversalBudget(10_000, 2_500) { now }
        assertTrue(budget.tryVisit())
        now += 2_499
        assertTrue(budget.tryVisit())
        now += 1
        assertFalse(budget.tryVisit())
        assertTrue(budget.truncated)
    }

    @Test fun traversalBudgetNotTruncatedWhenTreeFits() {
        val budget = TraversalBudget(100, 60_000) { 0L }
        repeat(50) { assertTrue(budget.tryVisit()) }
        assertFalse(budget.truncated)
        assertEquals(50, budget.visited)
    }
}

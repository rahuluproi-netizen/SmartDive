package inc.`fun`.joyride

/**
 * Pure decision logic for text entry into editors, terminals and other
 * custom views. Kept Android-free so route selection, the
 * password guard and traversal budgets are unit-testable.
 *
 * Why this exists: Termux's terminal view is not an editable
 * accessibility node, so the editor route (IME commit / ACTION_SET_TEXT
 * on a focused editable node) is refused with "no focused editor".
 * Terminals and most custom views do accept ACTION_PASTE, so the
 * fallback chain is: editor -> clipboard paste -> ACTION_SET_TEXT on
 * any editable node in the active window.
 */
internal object TextEntryLogic {

    enum class Route { EDITOR, CLIPBOARD_PASTE, SET_TEXT }

    /**
     * Ordered routes to attempt. A password/sensitive focus yields no
     * routes at all: text is never typed or pasted into password fields.
     * Clipboard paste is attempted whenever there is a focus candidate
     * or an editable node (paste is how terminals accept text);
     * SET_TEXT only when an editable node exists.
     */
    fun plan(
        focusIsPassword: Boolean,
        hasFocusCandidate: Boolean,
        hasEditableNode: Boolean,
    ): List<Route> {
        if (focusIsPassword) return emptyList()
        val routes = mutableListOf(Route.EDITOR)
        if (hasFocusCandidate || hasEditableNode) routes.add(Route.CLIPBOARD_PASTE)
        if (hasEditableNode) routes.add(Route.SET_TEXT)
        return routes
    }

    /** Enter key fallback order; password focus blocks every route. */
    fun enterPlan(focusIsPassword: Boolean, hasFocusCandidate: Boolean): List<String> {
        if (focusIsPassword) return emptyList()
        val routes = mutableListOf("ime_enter", "editor")
        if (hasFocusCandidate) routes.add("clipboard_paste")
        return routes
    }

    /**
     * Restore the previous clipboard only when we actually read one and
     * the paste consumed ours. If the previous content could not be
     * read (Android 10+ background clipboard restrictions), there is
     * nothing safe to restore.
     */
    fun shouldRestoreClipboard(previousReadable: Boolean, pasteAttempted: Boolean): Boolean =
        previousReadable && pasteAttempted

    /** Clipboard payload cap: generous for commands, bounded for safety. */
    const val MAX_CLIPBOARD_CHARS = 32768
    const val MAX_TYPE_CHARS = 8192

    fun clipboardAcceptable(length: Int): Boolean = length in 0..MAX_CLIPBOARD_CHARS
}

/**
 * Bounded accessibility-tree traversal: caps visited nodes and wall
 * time so observe/ui_tree/click_text can never hang a command on
 * a huge or pathological tree. [truncated] reports that the walk was
 * cut short, so callers can say so instead of pretending completeness.
 */
internal class TraversalBudget(
    private val maxVisited: Int,
    private val deadlineMs: Long,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val startedAt = nowMs()
    var visited: Int = 0
        private set
    var truncated: Boolean = false
        private set

    /** Call once per node before processing it. False = stop walking. */
    fun tryVisit(): Boolean {
        if (visited >= maxVisited || nowMs() - startedAt >= deadlineMs) {
            truncated = true
            return false
        }
        visited++
        return true
    }

    fun exhausted(): Boolean = truncated
}

package inc.`fun`.joyride

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Visual state of the Smart Dive cursor/mascot overlay. */
internal enum class CursorMode {
    IDLE, LISTENING, THINKING, ACTING, DRAGGING, SUCCESS, ERROR, SAFETY, MUTED, HIDDEN
}

/**
 * Single source of truth for cursor position/state. The dispatch layer
 * (ClaudeCommands), voice layer and safety hold update this; the overlay
 * view only renders it. Pure logic here is unit-tested.
 */
internal object CursorBus {
    @Volatile var mode: CursorMode = CursorMode.HIDDEN
        private set
    @Volatile var x: Float = -1f
        private set
    @Volatile var y: Float = -1f
        private set
    @Volatile var label: String = ""
        private set
    @Volatile var pressSeq: Long = 0
        private set
    @Volatile var travelMs: Long = 300
        private set
    @Volatile private var listener: (() -> Unit)? = null

    fun setListener(l: (() -> Unit)?) { listener = l }

    @Synchronized
    fun update(
        mode: CursorMode? = null,
        x: Float? = null,
        y: Float? = null,
        label: String? = null,
        travelMs: Long? = null,
        press: Boolean = false,
    ) {
        if (mode != null) this.mode = mode
        if (x != null) this.x = x
        if (y != null) this.y = y
        if (label != null) this.label = label
        if (travelMs != null) this.travelMs = travelMs
        if (press) pressSeq++
        listener?.invoke()
    }

    fun reset() = update(CursorMode.HIDDEN, -1f, -1f, "", 0)

    /** Valid mode transitions; transient modes always settle back. */
    fun canTransition(from: CursorMode, to: CursorMode): Boolean = when {
        from == to -> true
        to == CursorMode.HIDDEN || from == CursorMode.HIDDEN -> true
        to == CursorMode.IDLE -> true
        from == CursorMode.SAFETY -> to == CursorMode.IDLE || to == CursorMode.ERROR
        else -> true
    }

    fun clamp(value: Float, size: Int): Float =
        if (size <= 0) 0f else max(0f, min(size - 1f, value))

    fun clampPoint(x: Float, y: Float, width: Int, height: Int): Pair<Float, Float> =
        clamp(x, width) to clamp(y, height)

    /** Scale a point between screen sizes (rotation / different devices). */
    fun scalePoint(
        x: Float, y: Float, fromW: Int, fromH: Int, toW: Int, toH: Int,
    ): Pair<Float, Float> {
        if (fromW <= 0 || fromH <= 0) return clampPoint(x, y, toW, toH)
        return clampPoint(x * toW / fromW, y * toH / fromH, toW, toH)
    }

    /** Idle dock: right edge, vertically centred-ish, inside bounds. */
    fun dockPoint(width: Int, height: Int, marginPx: Float): Pair<Float, Float> =
        clampPoint(width - marginPx, height * 0.42f, width, height)

    /** Travel time grows with distance; speed pass lowered the
     *  floor/cap (was 220-420ms) — tap still lands on arrival. */
    fun travelFor(distancePx: Float, density: Float): Long {
        val dp = if (density > 0) distancePx / density else distancePx
        return (90 + dp * 0.32f).toLong().coerceIn(90, 260)
    }

    fun distance(x1: Float, y1: Float, x2: Float, y2: Float): Float =
        hypot(x2 - x1, y2 - y1)

    /** Interpolated points along a drag path, endpoints included. */
    fun dragPath(
        x1: Float, y1: Float, x2: Float, y2: Float, steps: Int,
    ): List<Pair<Float, Float>> {
        val n = max(1, steps)
        return (0..n).map { i ->
            val t = i.toFloat() / n
            (x1 + (x2 - x1) * t) to (y1 + (y2 - y1) * t)
        }
    }
}


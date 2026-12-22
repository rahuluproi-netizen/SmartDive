package inc.`fun`.joyride.skydive

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import inc.`fun`.joyride.CursorBus
import inc.`fun`.joyride.CursorCharacterView
import inc.`fun`.joyride.CursorFace
import inc.`fun`.joyride.CursorMode
import inc.`fun`.joyride.R
import kotlin.math.roundToInt

/** The cursor tip, pulse and injected touch all share the same screen coordinate.
 * Only the images move. Gesture delivery never waits for an animation. */
internal class SkydivePointer(context: Context) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private val glide = PathInterpolator(0.23f, 1f, 0.32f, 1f) // strong ease-out
    private val ink = 0xff161616.toInt()
    // A visual position only. Input authorization and gesture coordinates belong to the current window.
    private var destination: PointF? = null
    private var available = false
    private var greeting: SkydiveAnnouncement? = null
    private var greetingPending = false
    private var connecting = false
    // The rounded tip of the rendered cursor is at (4, 4) inside its 44 dp box.
    // Same cute character as the app opening/orb — one identity everywhere.
    private val cursor = CursorCharacterView(context, 44f)
    // Animate only rotation, around the tip. Gliding and pressing own translation and scale.
    private val idle = CursorIdle()
    private val rocking = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = CursorIdle.PERIOD_MS
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { cursor.rotation = idle.angle(it.currentPlayTime) }
    }
    private val pulse = object : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        override fun onDraw(canvas: Canvas) {
            pen.color = ink
            pen.strokeWidth = 5 * d
            canvas.drawCircle(width/2f, height/2f, 27*d, pen)
            pen.color = Color.WHITE
            pen.strokeWidth = 3 * d
            canvas.drawCircle(width/2f, height/2f, 27*d, pen)
        }
    }

    // State ring around the tip: colour/animation encode the real app state.
    private var mode: CursorMode = CursorMode.IDLE
    private var labelText: String = ""
    private var pressSeen: Long = 0
    private val ring = object : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f; val cy = height / 2f
            val color = when (mode) {
                CursorMode.LISTENING -> 0xffffffff.toInt()
                CursorMode.THINKING -> 0xff8e8ea0.toInt()
                CursorMode.ACTING, CursorMode.DRAGGING -> 0xffffffff.toInt()
                CursorMode.SUCCESS -> 0xff22c55e.toInt()
                CursorMode.ERROR -> 0xffef4444.toInt()
                CursorMode.SAFETY -> 0xfff59e0b.toInt()
                CursorMode.MUTED -> 0xff8e8ea0.toInt()
                else -> 0xffffffff.toInt()
            }
            val t = (System.currentTimeMillis() % 1600) / 1600f
            val pulseR = (16 + 5 * kotlin.math.sin(t * 6.283f)) * d
            pen.color = color; pen.strokeWidth = 2.2f * d
            if (mode == CursorMode.THINKING) {
                canvas.drawArc(cx - pulseR, cy - pulseR, cx + pulseR, cy + pulseR,
                    t * 360f, 240f, false, pen)
            } else {
                canvas.drawCircle(cx, cy, pulseR, pen)
            }
            fill.color = color
            canvas.drawCircle(cx, cy, 3.2f * d, fill)
            if (mode == CursorMode.SUCCESS) {
                pen.color = color; pen.strokeWidth = 3f * d; pen.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(cx - 7*d, cy, cx - 2*d, cy + 5*d, pen)
                canvas.drawLine(cx - 2*d, cy + 5*d, cx + 8*d, cy - 6*d, pen)
            }
            if (mode == CursorMode.ERROR || mode == CursorMode.MUTED) {
                pen.color = color; pen.strokeWidth = 3f * d; pen.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(cx - 6*d, cy - 6*d, cx + 6*d, cy + 6*d, pen)
                canvas.drawLine(cx + 6*d, cy - 6*d, cx - 6*d, cy + 6*d, pen)
            }
            postInvalidateDelayed(50)
        }
    }
    private val tag = android.widget.TextView(context).apply {
        textSize = 13f
        setTextColor(Color.WHITE)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(0xe6161616.toInt()); cornerRadius = 14 * d
            setStroke(maxOf(1, (1 * d).toInt()), 0x552a2a2a)
        }
        setPadding((12*d).toInt(), (6*d).toInt(), (12*d).toInt(), (6*d).toInt())
        alpha = 0f
    }
    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        clipChildren = false // Let the greeting's shadow extend beyond the text view.
        // Touch coordinates and the parked cursor are measured from the left edge.
        layoutDirection = LAYOUT_DIRECTION_LTR
        addView(ring, (56*d).toInt(), (56*d).toInt())
        addView(pulse, (62*d).toInt(), (62*d).toInt())
        addView(cursor, (44*d).toInt(), (44*d).toInt())
        addView(tag, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START))
        cursor.pivotX = 4 * d
        cursor.pivotY = 4 * d
        targetChanged(false)
    }

    private fun prepareBubble() {
        if (greeting != null) return
        greeting = SkydiveAnnouncement(context, GREETING_MS, besideCursor = true).apply {
            // Keep the moving tip in front. A separate alpha layer would clip the soft shadow.
            translationZ = -1f
            forceHasOverlappingRendering(false)
        }
        addView(greeting, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            rightMargin = (12*d).roundToInt()
        })
    }

    fun connecting() {
        prepareBubble()
        connecting = true
        greetingPending = true
        showIfReady()
    }

    fun greet() {
        if (greeting != null && !connecting) return
        prepareBubble()
        connecting = false
        greetingPending = true
        if (!available) targetChanged(false) else showIfReady()
    }

    fun finishConnecting() {
        connecting = false
        dismissGreeting()
        if (!available) targetChanged(false)
    }

    fun dismissGreeting() {
        greetingPending = false
        greeting?.fadeOut()
    }

    fun targetChanged(available: Boolean) {
        this.available = available
        pulse.animate().cancel()
        pulse.alpha = 0f
        if (available || connecting) {
            // Leaving a guarded screen must not leave the cursor stuck in
            // the amber blocked state (safety hold keeps its own label).
            if (available && CursorBus.mode == CursorMode.SAFETY &&
                CursorBus.label == "Blocked here") {
                CursorBus.update(mode = CursorMode.IDLE, label = "")
            }
            showIfReady()
        } else if (CursorBus.mode != CursorMode.HIDDEN && width > 0) {
            // Guarded screen (password/permission/own app): stay visible,
            // docked at the edge in the amber safety state — never vanish.
            greeting?.dismiss()
            val (dx, dy) = CursorBus.dockPoint(width, height, 30 * d)
            CursorBus.update(mode = CursorMode.SAFETY, x = dx, y = dy,
                label = "Blocked here", travelMs = 320)
            move(dx, dy, false, 320)
            ring.alpha = 1f
        } else {
            greeting?.dismiss()
            cursor.animate().cancel()
            cursor.alpha = 0f
            ring.alpha = 0f
            stopIdle()
        }
    }

    private fun stopIdle() {
        rocking.cancel()
        cursor.rotation = 0f
        idle.reset()
    }

    override fun onDetachedFromWindow() {
        stopIdle()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw > 0 && oldh > 0) {
            val last = destination
            if (last != null) {
                val (nx, ny) = CursorBus.scalePoint(last.x, last.y, oldw, oldh, w, h)
                destination = PointF(nx, ny)
                CursorBus.update(x = nx, y = ny, travelMs = 0)
                post { syncFromBus() }
            }
            if (connecting) greetingPending = true else dismissGreeting()
        }
        showIfReady()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val bubble = greeting ?: return
        if (bubble.visibility == VISIBLE) {
            // Align the middle of the bubble with Joy's eyes, including wrapped text.
            val top = (cursor.y + 17*d - bubble.height / 2f).roundToInt()
            bubble.offsetTopAndBottom(top - bubble.top)
        }
    }

    private fun showIfReady() {
        if ((!available && !connecting) || width == 0 || height == 0) return
        // Show connection status before Home is ready without enabling input.
        if (cursor.alpha == 0f) {
            val last = destination
            // Park Joy just left of center, with the eyes one-third down the screen.
            val startX = width * .38f - cursor.measuredWidth / 2f + cursor.pivotX
            val startY = height / 3f - 17*d + cursor.pivotY
            move(last?.x ?: startX, last?.y ?: startY, false, 0)
        }
        val bubble = greeting ?: return
        if (!isAttachedToWindow) return
        if (!rocking.isStarted && ValueAnimator.areAnimatorsEnabled()) rocking.start()
        if (!greetingPending) return
        // onSizeChanged runs after measuring the children. Change the text outside that layout.
        if (isInLayout) {
            post { showIfReady() }
            return
        }
        val params = bubble.layoutParams as LayoutParams
        params.leftMargin = (cursor.x + cursor.width + 8*d).roundToInt()
        val text = if (connecting) R.string.connecting else R.string.voice_greeting
        greetingPending = !bubble.show(context.getString(text), persistent = connecting)
    }


    /** Render the single source of truth (CursorBus). Main thread only. */
    fun syncFromBus() {
        val m = CursorBus.mode
        mode = m
        cursor.face = when (m) {
            CursorMode.LISTENING -> CursorFace.LISTENING
            CursorMode.THINKING -> CursorFace.THINKING
            CursorMode.ACTING, CursorMode.DRAGGING -> CursorFace.ACTING
            CursorMode.SUCCESS -> CursorFace.HAPPY
            CursorMode.ERROR -> CursorFace.ERROR
            CursorMode.SAFETY -> CursorFace.SAFETY
            CursorMode.MUTED -> CursorFace.MUTED
            else -> CursorFace.IDLE
        }
        if (m == CursorMode.HIDDEN) {
            cursor.animate().cancel(); cursor.alpha = 0f
            ring.alpha = 0f; tag.alpha = 0f; stopIdle(); return
        }
        available = true
        val bx = CursorBus.x; val by = CursorBus.y
        if (bx >= 0 && by >= 0 && width > 0) {
            val (cx, cy) = CursorBus.clampPoint(bx, by, width, height)
            val press = CursorBus.pressSeq != pressSeen
            pressSeen = CursorBus.pressSeq
            move(cx, cy, press, CursorBus.travelMs)
        } else if (cursor.alpha == 0f) {
            showIfReady()
        }
        ring.alpha = 1f
        labelText = CursorBus.label
        if (labelText.isNotEmpty()) {
            tag.text = labelText
            tag.animate().alpha(1f).setDuration(180).start()
            post {
                val tx = (cursor.x + 34 * d).coerceAtMost(maxOf(0f, width - tag.width - 8 * d))
                tag.translationX = tx
                tag.translationY = (cursor.y + 30 * d).coerceAtMost(maxOf(0f, height - tag.height - 8 * d))
            }
        } else tag.animate().alpha(0f).setDuration(180).start()
        if (m == CursorMode.ERROR) {
            cursor.animate().translationXBy(6 * d).setDuration(50)
                .withEndAction { cursor.animate().translationXBy(-12 * d).setDuration(70)
                    .withEndAction { cursor.animate().translationXBy(6 * d).setDuration(50).start() }.start() }.start()
        }
        ring.invalidate()
    }

    fun point(x: Float, y: Float, press: Boolean = false, travelMs: Long = 300) {
        available = true
        dismissGreeting()
        val (cx, cy) = if (width > 0) CursorBus.clampPoint(x, y, width, height) else x to y
        CursorBus.update(x = cx, y = cy, travelMs = travelMs, press = press)
        pressSeen = CursorBus.pressSeq
        move(cx, cy, press, travelMs)
    }

    private fun move(x: Float, y: Float, press: Boolean, travelMs: Long) {
        val moved = destination?.equals(x, y) != true
        if (moved) destination = PointF(x, y)
        if (width == 0 || height == 0) return
        if (rocking.isStarted && (moved || press)) {
            idle.move(rocking.currentPlayTime, if (press) maxOf(travelMs, PRESS_MS) else travelMs)
        }
        val left = x - cursor.pivotX
        val top = y - cursor.pivotY
        val sx = if (x + 41*d > width) -1f else 1f
        val sy = if (y + 41*d > height) -1f else 1f
        // A move and its click often arrive before the same display frame. Scale independently
        // so the click never cancels the trip to the point or delays the injected gesture.
        if (moved || cursor.alpha == 0f) {
            cursor.animate().cancel()
            cursor.scaleX = sx
            cursor.scaleY = sy
            if (cursor.alpha == 0f) {
                cursor.translationX = left
                cursor.translationY = top
                cursor.alpha = 1f
            } else {
                // Lean into the direction of travel, settle upright on arrival.
                val dx = left - cursor.translationX
                cursor.tiltDeg = (dx / d).coerceIn(-14f, 14f)
                cursor.animate().translationX(left).translationY(top)
                    .setDuration(travelMs).setInterpolator(glide)
                    .withEndAction { cursor.tiltDeg = 0f }.start()
            }
        }
        ring.translationX = x - 28 * d
        ring.translationY = y - 28 * d
        if (ring.alpha == 0f && CursorBus.mode != CursorMode.HIDDEN) ring.alpha = 1f
        if (!press) return
        pulse.animate().cancel()
        pulse.translationX = x - 31*d
        pulse.translationY = y - 31*d
        pulse.alpha = 1f
        pulse.scaleX = .25f
        pulse.scaleY = .25f
        pulse.animate().scaleX(1f).scaleY(1f).alpha(0f).setDuration(310).start()
        cursor.squash = 0.78f
        cursor.scaleX = sx * .92f
        cursor.scaleY = sy * .92f
        cursor.animate().scaleX(sx).scaleY(sy).setDuration(PRESS_MS)
            .setInterpolator(android.view.animation.OvershootInterpolator(2f))
            .withEndAction { cursor.squash = 1f }.start()
    }

    private companion object {
        const val GREETING_MS = 3_000L
        const val PRESS_MS = 190L
    }
}

package inc.`fun`.joyride

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Motion system (presentation only).
 *
 * Principles, translated from the installed design skills to native Views:
 * one orchestrated opening moment, springs that animate from the current
 * value and can be interrupted, press feedback on pointer-down, transform/
 * alpha only, reduced motion respected, nothing animated on frequent actions.
 */

/** Pure spring integrator (semi-implicit Euler). Unit-tested. */
internal class Spring(
    var value: Float,
    var target: Float = value,
    var velocity: Float = 0f,
    val stiffness: Float = 180f,
    val dampingRatio: Float = 0.82f,
) {
    fun step(dtSeconds: Float): Float {
        // Crash safety: a NaN/Infinity anywhere snaps to target, never
        // propagates into view transforms or loops forever unsettled.
        if (!value.isFinite() || !target.isFinite() ||
            !velocity.isFinite() || !dtSeconds.isFinite()) {
            value = if (target.isFinite()) target else 0f
            velocity = 0f
            return value
        }
        val dt = dtSeconds.coerceIn(0.001f, 0.05f)
        val damping = 2f * dampingRatio * sqrt(stiffness.coerceAtLeast(0f))
        val accel = stiffness * (target - value) - damping * velocity
        velocity = (velocity + accel * dt).coerceIn(-5000f, 5000f)
        value += velocity * dt
        if (!value.isFinite() || settled) { value = target; velocity = 0f }
        return value
    }

    val settled: Boolean
        get() = value.isFinite() && velocity.isFinite() &&
            abs(target - value) < 0.001f && abs(velocity) < 0.01f

    /** Retarget mid-flight, carrying velocity (interruptible). */
    fun retarget(newTarget: Float) {
        if (newTarget.isFinite()) target = newTarget
    }
}

/** Opening sequence timing. Pure, unit-tested. Total ~1.1s, skippable. */
internal object OpeningTimeline {
    const val DROP_MS = 520L       // fall from top, spring overshoot
    const val LAND_MS = 180L       // squash on land
    const val HOP_MS = 260L        // happy hop + look around
    const val SETTLE_MS = 240L     // glide to rest, content staggered in
    const val TOTAL_MS = DROP_MS + LAND_MS + HOP_MS + SETTLE_MS

    enum class Phase { DROP, LAND, HOP, SETTLE, DONE }

    fun phaseAt(elapsedMs: Long, reducedMotion: Boolean): Phase {
        if (reducedMotion) return Phase.DONE
        return when {
            elapsedMs < DROP_MS -> Phase.DROP
            elapsedMs < DROP_MS + LAND_MS -> Phase.LAND
            elapsedMs < DROP_MS + LAND_MS + HOP_MS -> Phase.HOP
            elapsedMs < TOTAL_MS -> Phase.SETTLE
            else -> Phase.DONE
        }
    }

    /** Squash factor (1 = normal) during the land phase. */
    fun squashAt(elapsedMs: Long): Float {
        val t = (elapsedMs - DROP_MS).toFloat() / LAND_MS
        if (t < 0f || t > 1f) return 1f
        // Dip to 0.78 mid-land, recover with slight overshoot.
        return 1f - 0.22f * kotlin.math.sin(t * Math.PI.toFloat())
    }

    /** Content stagger delay for child [index]; capped so it never drags. */
    fun staggerDelayMs(index: Int, reducedMotion: Boolean): Long =
        if (reducedMotion) 0L else min(index * 45L, 270L)
}

internal object Motion {
    /** Strong ease-out (Emil Kowalski curve), for entrances/exits. */
    val easeOut = PathInterpolator(0.23f, 1f, 0.32f, 1f)
    /** Strong ease-in-out, for on-screen movement/morphs. */
    val easeInOut = PathInterpolator(0.77f, 0f, 0.175f, 1f)

    fun reducedMotion(ctx: Context): Boolean = runCatching {
        val scale = Settings.Global.getFloat(
            ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        scale == 0f
    }.getOrDefault(false)

    /**
     * Press feedback on pointer-down: scale 0.97, spring back on release.
     * Never consumes the event, so clicks/behaviour are untouched.
     */
    fun pressable(view: View) {
        runCatching {
            if (reducedMotion(view.context)) return
            view.setOnTouchListener { v, e ->
                runCatching {
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN ->
                            v.animate().scaleX(0.97f).scaleY(0.97f)
                                .setDuration(110).setInterpolator(easeOut).start()
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                            v.animate().scaleX(1f).scaleY(1f)
                                .setDuration(180).setInterpolator(easeOut).start()
                    }
                }
                false
            }
        }
    }

    /** One staggered fade+rise for a screen's children (first show only). */
    fun enterStagger(container: ViewGroup, reduced: Boolean) {
        if (reduced) return
        runCatching { enterStaggerInner(container) }
    }

    private fun enterStaggerInner(container: ViewGroup) {
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            child.alpha = 0f
            child.translationY = 18f * container.resources.displayMetrics.density
            child.animate().alpha(1f).translationY(0f)
                .setStartDelay(OpeningTimeline.staggerDelayMs(i, false))
                .setDuration(320).setInterpolator(easeOut).start()
        }
    }

    /** Sheet/screen transition: slide+fade from the trigger direction. */
    fun screenEnter(root: View, reduced: Boolean) {
        if (reduced) return
        runCatching {
            root.alpha = 0f
            root.translationY = 14f * root.resources.displayMetrics.density
            root.animate().alpha(1f).translationY(0f)
                .setDuration(260).setInterpolator(easeOut)
                .withEndAction { root.alpha = 1f; root.translationY = 0f }
                .start()
        }.onFailure { root.alpha = 1f; root.translationY = 0f }
    }
}

/** Face of the cursor character, driven by real app state only. */
internal enum class CursorFace { IDLE, LISTENING, THINKING, ACTING, HAPPY, ERROR, SAFETY, MUTED }

/**
 * The original cute cursor (Joy): the soft rounded pointer blob with two
 * black oval eyes from upstream Joyride (R.drawable.cursor), kept exactly
 * as-is. Drawn identically in the opening animation, voice orb, welcome
 * mark and the
 * accessibility overlay cursor. State is shown by the ring/label/accent
 * dot around it, never by redrawing the character.
 */
internal object CursorCharacter {
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 }
    @Volatile private var bitmap: Bitmap? = null

    private fun bitmap(resources: Resources): Bitmap? {
        bitmap?.let { return it }
        return runCatching {
            BitmapFactory.decodeResource(resources, R.drawable.cursor)
        }.getOrNull()?.also { bitmap = it }
    }

    fun accentColor(face: CursorFace): Int = when (face) {
        CursorFace.HAPPY -> 0xff22c55e.toInt()
        CursorFace.ERROR -> 0xffef4444.toInt()
        CursorFace.SAFETY, CursorFace.MUTED -> 0xfff59e0b.toInt()
        CursorFace.THINKING -> 0xff8e8ea0.toInt()
        else -> 0xffffffff.toInt()
    }

    /**
     * Draw the old cursor with its rounded tip at (tipX, tipY); [size] is
     * body height. [squash] 1 = normal, <1 squashed; [tiltDeg] leans toward
     * movement; [blink] gives a tiny dip; [lookX] shifts it slightly.
     */
    fun draw(canvas: Canvas, resources: Resources, tipX: Float, tipY: Float,
             size: Float, face: CursorFace, squash: Float = 1f,
             tiltDeg: Float = 0f, blink: Float = 0f, lookX: Float = 0f) {
        if (!size.isFinite() || size <= 0f || !tipX.isFinite() ||
            !tipY.isFinite()) return
        val bmp = bitmap(resources) ?: return
        canvas.save()
        canvas.translate(tipX + lookX * size * 0.02f, tipY)
        canvas.rotate(tiltDeg)
        val sy = squash.coerceIn(0.5f, 1.3f) *
            (1f - blink.coerceIn(0f, 1f) * 0.06f)
        canvas.scale(2f - squash.coerceIn(0.5f, 1.3f), sy)
        val s = size
        canvas.drawOval(s * 0.05f, s * 0.92f, s * 0.72f, s * 1.02f, shadow)
        // Old art: tip at ~(4,4) inside its square box, body fills the box.
        val inset = s * 0.09f
        canvas.drawBitmap(bmp, null,
            RectF(-inset, -inset, s - inset, s - inset), bitmapPaint)
        if (face != CursorFace.IDLE && face != CursorFace.LISTENING &&
            face != CursorFace.ACTING) {
            accent.color = accentColor(face)
            canvas.drawCircle(s * 0.80f, s * 0.82f, s * 0.055f, accent)
        }
        canvas.restore()
    }
}

/** Standalone character view (opening animation, auth mark). Blinks idly. */
internal class CursorCharacterView(
    context: Context, private val sizeDp: Float = 72f,
) : View(context) {
    var face: CursorFace = CursorFace.IDLE
        set(v) { field = v; invalidate() }
    var squash: Float = 1f
        set(v) { field = v; invalidate() }
    var tiltDeg: Float = 0f
        set(v) { field = v; invalidate() }
    var lookX: Float = 0f
        set(v) { field = v; invalidate() }
    private var blink = 0f
    private val handler = Handler(Looper.getMainLooper())
    private val blinker = object : Runnable {
        override fun run() {
            blink = 1f; invalidate()
            handler.postDelayed({ blink = 0f; invalidate() }, 130)
            if (isAttachedToWindow) handler.postDelayed(this, 2800)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!Motion.reducedMotion(context)) handler.postDelayed(blinker, 1600)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    override fun onMeasure(w: Int, h: Int) {
        val s = Ui.dp(context, sizeDp)
        setMeasuredDimension(s, s)
    }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height) * 0.86f
        CursorCharacter.draw(canvas, resources, width * 0.10f, height * 0.06f, size,
            face, squash, tiltDeg, blink, lookX)
    }
}

/** Which LayoutParams subclass a parent requires. Pure, unit-tested. */
internal enum class ParamsKind {
    FRAME, LINEAR, GENERIC;
    companion object {
        fun forParent(isFrame: Boolean, isLinear: Boolean): ParamsKind = when {
            isFrame -> FRAME
            isLinear -> LINEAR
            else -> GENERIC
        }
    }
}

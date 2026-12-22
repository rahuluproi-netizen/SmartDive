package inc.`fun`.joyride

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import inc.`fun`.joyride.skydive.SkydiveWindows
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sin

// ---- Design tokens (minimalist black/white) ----
// Flat near-black surfaces, hairline borders, white primary action.
// No gradients, no glass, no glow.
internal object Ui {
    const val BG = 0xff0d0d0d.toInt()
    const val SURFACE = 0xff161616.toInt()
    const val SURFACE_HIGH = 0xff1f1f1f.toInt()
    const val TEXT = 0xffffffff.toInt()
    const val ON_PRIMARY = 0xff0d0d0d.toInt()
    const val SUB = 0xff8e8ea0.toInt()
    const val FAINT = 0xff8e8ea0.toInt()
    const val BORDER = 0xff2a2a2a.toInt()
    const val GREEN = 0xff22c55e.toInt()
    const val AMBER = 0xfff59e0b.toInt()
    const val RED = 0xffef4444.toInt()

    fun dp(ctx: Context, v: Float) = (v * ctx.resources.displayMetrics.density).toInt()

    /** Flat card surface with hairline border. */
    fun glass(ctx: Context, radiusDp: Float = 20f): GradientDrawable =
        GradientDrawable().apply {
            setColor(SURFACE)
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setStroke(maxOf(1, dp(ctx, 1f)), BORDER)
        }

    fun surfaceHigh(ctx: Context, radiusDp: Float = 16f): GradientDrawable =
        GradientDrawable().apply {
            setColor(SURFACE_HIGH)
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setStroke(maxOf(1, dp(ctx, 1f)), BORDER)
        }

    /** White primary button surface (black text on top). */
    fun primary(ctx: Context): GradientDrawable =
        GradientDrawable().apply {
            setColor(TEXT)
            cornerRadius = dp(ctx, 16f).toFloat()
        }

    /** Stop/danger: flat dark surface, red hairline, white text. */
    fun danger(ctx: Context): GradientDrawable =
        GradientDrawable().apply {
            setColor(SURFACE_HIGH)
            cornerRadius = dp(ctx, 16f).toFloat()
            setStroke(maxOf(1, dp(ctx, 1f)), RED)
        }

    /** Status pill state -> dot colour + label. Pure, unit-tested. */
    fun pillState(session: Boolean, geminiLive: Boolean, geminiError: Boolean,
                  controls: Boolean, remainingMs: Long): Pair<Int, String> = when {
        geminiError -> RED to "Error"
        geminiLive -> GREEN to "Live " + mmss(remainingMs)
        session -> GREEN to "Session " + mmss(remainingMs)
        controls -> GREEN to "Ready"
        else -> AMBER to "Controls off"
    }

    fun mmss(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    fun label(ctx: Context, text: String, size: Float, color: Int,
              bold: Boolean = false, gravity: Int = Gravity.START): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            this.gravity = gravity
            includeFontPadding = false
            typeface = Typeface.create(
                if (bold) "sans-serif-medium" else "sans-serif",
                if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
}

/** Solid near-black backdrop (no gradient/glow). */
internal class BackdropView(context: Context) : View(context) {
    private val paint = Paint().apply { color = Ui.BG }
    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }
}

/**
 * Minimal voice orb: one plain white circle. Scales with voice level,
 * ring while thinking/connecting, red on error, amber on safety/muted.
 * No gradient, no glow, no orbit decoration.
 */
internal class OrbView(context: Context, private val sizeDp: Float = 140f) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handler = Handler(Looper.getMainLooper())
    private var phase = 0f
    private val levelSpring = Spring(0.12f, stiffness = 120f, dampingRatio = 0.9f)
    private val tick = object : Runnable {
        override fun run() {
            phase += 0.12f
            invalidate()
            if (isAttachedToWindow) handler.postDelayed(this, 50)
        }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); handler.post(tick) }
    override fun onDetachedFromWindow() {
        handler.removeCallbacks(tick); super.onDetachedFromWindow()
    }
    override fun onMeasure(w: Int, h: Int) {
        val s = Ui.dp(context, sizeDp)
        setMeasuredDimension(s, s)
    }
    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val listening = Voice.listening ||
            GeminiLive.state == GeminiLive.State.LISTENING ||
            GeminiLive.state == GeminiLive.State.LIVE
        val speaking = Voice.speaking ||
            GeminiLive.state == GeminiLive.State.SPEAKING
        val connecting = GeminiLive.state == GeminiLive.State.CONNECTING
        val error = GeminiLive.state == GeminiLive.State.ERROR
        val level = when {
            Voice.listening -> ((Voice.rmsDb + 2f) / 12f).coerceIn(0.15f, 1f)
            speaking -> 0.45f + 0.2f * abs(sin(phase * 2f))
            listening -> 0.35f + 0.12f * sin(phase * 2f)
            else -> 0.12f + 0.03f * sin(phase)
        }
        // Spring-smoothed amplitude so the character feels alive, never jittery.
        levelSpring.retarget(level)
        levelSpring.step(0.05f)
        val smooth = levelSpring.value.coerceIn(0f, 1f)
        val base = width * 0.30f
        val r = base * (0.72f + 0.55f * smooth)
        // hairline state ring
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1f, width * 0.008f)
        paint.color = when {
            error -> Ui.RED
            Voice.muted -> Ui.AMBER
            connecting -> Ui.SUB
            listening || speaking -> Ui.BORDER
            else -> Ui.BORDER
        }
        canvas.drawCircle(cx, cy, width * 0.46f, paint)
        if (connecting) {
            paint.color = Ui.TEXT
            paint.strokeWidth = maxOf(2f, width * 0.014f)
            val start = (phase * 140f) % 360f
            canvas.drawArc(cx - width * 0.46f, cy - width * 0.46f,
                cx + width * 0.46f, cy + width * 0.46f, start, 90f, false, paint)
        }
        // The cursor character lives here too — same identity as the
        // opening drop and the overlay cursor. It breathes with real
        // voice amplitude (spring-smoothed) and wears the real state.
        val face = when {
            error -> CursorFace.ERROR
            Voice.muted -> CursorFace.MUTED
            connecting -> CursorFace.THINKING
            speaking -> CursorFace.HAPPY
            listening -> CursorFace.LISTENING
            else -> CursorFace.IDLE
        }
        val blink = if ((phase % 56f) < 2.6f) 1f else 0f
        val charSize = r * 1.9f
        CursorCharacter.draw(canvas, resources, cx - charSize * 0.42f,
            cy - charSize * 0.52f, charSize, face,
            squash = 1f - smooth * 0.05f,
            tiltDeg = sin(phase * 0.7f) * 2.5f,
            blink = blink,
            lookX = sin(phase * 0.35f) * 0.6f)
    }
}

/** Five animated bars reflecting listening level / speaking state. */
internal class VoiceBarsView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }
    private val handler = Handler(Looper.getMainLooper())
    private var phase = 0f
    private val tick = object : Runnable {
        override fun run() {
            phase += 0.35f
            invalidate()
            if (isAttachedToWindow) handler.postDelayed(this, 80)
        }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); handler.post(tick) }
    override fun onDetachedFromWindow() {
        handler.removeCallbacks(tick); super.onDetachedFromWindow()
    }
    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(Ui.dp(context, 170f), Ui.dp(context, 52f))
    override fun onDraw(canvas: Canvas) {
        val geminiActive = GeminiLive.state == GeminiLive.State.LISTENING ||
            GeminiLive.state == GeminiLive.State.SPEAKING ||
            GeminiLive.state == GeminiLive.State.LIVE
        val active = Voice.listening || Voice.speaking || geminiActive
        val level = when {
            Voice.listening -> ((Voice.rmsDb + 2f) / 12f).coerceIn(0.12f, 1f)
            Voice.speaking -> 0.55f
            GeminiLive.state == GeminiLive.State.SPEAKING -> 0.7f
            geminiActive -> 0.4f
            else -> 0.08f
        }
        paint.color = when {
            Voice.muted -> Ui.AMBER
            active -> Ui.TEXT
            else -> 0xff3a3a3a.toInt()
        }
        paint.strokeWidth = width / 22f
        val cy = height / 2f
        for (i in 0 until 5) {
            val x = width * (i + 0.5f) / 5f
            val wave = if (active) abs(sin(phase + i * 0.9f)) else 0.25f
            val half = (height / 2f - 4f) * level * (0.35f + 0.65f * wave)
            canvas.drawLine(x, cy - half, x, cy + half, paint)
        }
    }
}

/**
 * Smart Dive: dead-simple public build. First launch is a 3-step setup
 * (welcome, paste a free Gemini API key, permissions checklist); after
 * that the home screen is one tap to Gemini Live. No accounts, no server,
 * no sign-in — the user's own key talks only to Google.
 */
class MainActivity : Activity() {
    private val listener: () -> Unit = { refresh() }
    private val handler = Handler(Looper.getMainLooper())
    private var statusTitle: TextView? = null
    private var statusSub: TextView? = null
    private var timerView: TextView? = null
    private var transcriptView: TextView? = null
    private var geminiButton: TextView? = null
    private var sessionButton: TextView? = null
    private var micCard: TextView? = null
    private var muteCard: TextView? = null
    private var liveCard: TextView? = null
    private var controlsCard: TextView? = null
    private var connDot: View? = null
    private var pillView: TextView? = null
    private var helpVisible = false
    private var helpView: TextView? = null
    private var lastTranscriptText: String? = null
    private var pillPulsing = false
    private var pendingGeminiStart = false
    private var currentScreen = "home"
    private var openingShown = false
    // Onboarding / settings transient views.
    private var keyField: EditText? = null
    private var keyStatus: TextView? = null
    private var keyContinueBtn: TextView? = null
    private var validatingKey = false
    private var permChecks = mutableMapOf<String, TextView>()
    private var permSummary: TextView? = null
    private var permStartBtn: TextView? = null
    private var taskGoalField: EditText? = null
    private var taskStatusView: TextView? = null
    private var taskLogView: TextView? = null
    private var taskConfirmRow: LinearLayout? = null
    private var taskStopBtn: TextView? = null

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    companion object {
        private const val REQ_NOTIFICATIONS = 1
        private const val REQ_MIC = 2
        private const val REQ_PROJECTION = 3
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashCapture.install(this)
        Phase2Alarms.onDeviceReady(this)
        super.onCreate(savedInstanceState)
        Voice.screenOpener = { screen ->
            handler.post { openScreen(screen) }
        }
        showCurrent()
        playOpening()
        handleAutostart(intent)
        handleOpenScreen(intent)
        handleRunGoal(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAutostart(intent)
        handleOpenScreen(intent)
        handleRunGoal(intent)
    }

    private fun handleRunGoal(intent: Intent?) {
        val goal = intent?.getStringExtra("run_goal") ?: return
        intent.removeExtra("run_goal")
        if (TaskEngine.executor == null) {
            ClaudeForeground.start(this, stay = true)
            awaitSessionThen { startTaskNow(goal) }
        } else startTaskNow(goal)
    }

    private fun handleOpenScreen(intent: Intent?) {
        val screen = intent?.getStringExtra("open_screen") ?: return
        intent.removeExtra("open_screen")
        openScreen(screen)
    }

    private fun openScreen(screen: String) {
        when (screen) {
            "learning" -> showLearning()
            "teach" -> showTeach()
            "settings" -> showSettings()
            "privacy" -> showPrivacy()
            "about" -> showAbout()
            "tasks" -> showTasks()
            "skills" -> showSkills()
            "schedules" -> showSchedules()
            "phase2settings" -> showPhase2Settings()
            "permissions" -> showPermissions(fromSetup = false)
            else -> showCurrent()
        }
    }

    override fun onResume() {
        super.onResume()
        ClaudeForeground.addListener(listener)
        Voice.addListener(listener)
        GeminiLive.addListener(listener)
        handler.post(ticker)
        refresh()
    }

    override fun onPause() {
        ClaudeForeground.removeListener(listener)
        Voice.removeListener(listener)
        GeminiLive.removeListener(listener)
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    /** Returning users (key saved + setup done) go straight home. */
    private fun showCurrent() {
        when (OnboardingLogic.initialStep(
            Store.setupDone(this), GeminiKeyStore.hasKey(this))) {
            OnboardingLogic.Step.DONE -> showHome()
            OnboardingLogic.Step.PERMISSIONS ->
                showPermissions(fromSetup = true)
            else -> showWelcome()
        }
    }

    /**
     * Hero moment: the cute cursor drops from the top with spring physics,
     * squashes on land, hops happily, then settles as content staggers in.
     * One orchestrated ~1.1s sequence, tap to skip, reduced-motion = instant.
     * Purely presentational — input is never blocked after it ends.
     */
    private fun playOpening() {
        if (openingShown) return
        openingShown = true
        // Animation must never crash the app: any failure = static UI.
        runCatching { playOpeningInner() }
    }

    private fun playOpeningInner() {
        val reduced = Motion.reducedMotion(this)
        if (reduced) return
        val content = window.decorView.findViewById<ViewGroup>(android.R.id.content)
            ?: return
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Ui.BG)
            isClickable = true
        }
        val character = CursorCharacterView(this, 92f)
        overlay.addView(character, FrameLayout.LayoutParams(
            Ui.dp(this, 92f), Ui.dp(this, 92f), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        content.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val density = resources.displayMetrics.density
        val startY = -120f * density
        val landY = resources.displayMetrics.heightPixels * 0.30f
        character.translationY = startY
        val spring = Spring(startY, landY, stiffness = 90f, dampingRatio = 0.62f)
        val startedAt = System.currentTimeMillis()
        var finished = false
        fun finish() {
            if (finished) return
            finished = true
            overlay.animate().alpha(0f).setDuration(220)
                .setInterpolator(Motion.easeOut)
                .withEndAction { runCatching { content.removeView(overlay) } }.start()
        }
        overlay.setOnClickListener { finish() }
        val frame = object : Runnable {
            override fun run() {
                if (finished || isFinishing || isDestroyed) {
                    runCatching { content.removeView(overlay) }
                    return
                }
                runCatching { frameStep() }
                    .onFailure { finish() }
            }

            private fun frameStep() {
                val elapsed = System.currentTimeMillis() - startedAt
                when (OpeningTimeline.phaseAt(elapsed, false)) {
                    OpeningTimeline.Phase.DROP -> {
                        spring.step(0.016f)
                        character.translationY = spring.value
                        character.tiltDeg = (spring.velocity / density)
                            .coerceIn(-60f, 60f) * 0.04f
                        character.face = CursorFace.ACTING
                    }
                    OpeningTimeline.Phase.LAND -> {
                        character.translationY = landY
                        character.squash = OpeningTimeline.squashAt(elapsed)
                        character.tiltDeg = 0f
                        character.face = CursorFace.HAPPY
                    }
                    OpeningTimeline.Phase.HOP -> {
                        val t = (elapsed - OpeningTimeline.DROP_MS -
                            OpeningTimeline.LAND_MS).toFloat() /
                            OpeningTimeline.HOP_MS
                        character.squash = 1f
                        character.translationY = landY -
                            kotlin.math.sin(t * Math.PI.toFloat()) * 26f * density
                        character.lookX = kotlin.math.sin(t * 6.28f)
                        character.face = CursorFace.HAPPY
                    }
                    OpeningTimeline.Phase.SETTLE -> {
                        val t = (elapsed - OpeningTimeline.DROP_MS -
                            OpeningTimeline.LAND_MS - OpeningTimeline.HOP_MS)
                            .toFloat() / OpeningTimeline.SETTLE_MS
                        character.translationY = landY -
                            t * landY * 0.55f
                        character.scaleX = 1f - t * 0.35f
                        character.scaleY = 1f - t * 0.35f
                        character.lookX = 0f
                        character.face = CursorFace.IDLE
                        overlay.alpha = 1f - t
                    }
                    OpeningTimeline.Phase.DONE -> { finish(); return }
                }
                handler.postDelayed(this, 16)
            }
        }
        handler.post(frame)
        handler.postDelayed({ if (!finished) finish() },
            OpeningTimeline.TOTAL_MS + 600)
    }


    // ---------- layout helpers ----------
    private fun screen(content: LinearLayout): FrameLayout {
        val root = FrameLayout(this)
        root.addView(BackdropView(this), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        scroll.addView(content, correctParams(scroll,
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // One orchestrated entrance per screen; never blocks input.
        val reduced = Motion.reducedMotion(this)
        root.post {
            Motion.screenEnter(root, reduced)
            Motion.enterStagger(content, reduced)
        }
        return root
    }

    /**
     * LayoutParams whose type matches the actual parent. A child of a
     * FrameLayout/ScrollView carrying LinearLayout.LayoutParams crashes in
     * onMeasure (ClassCastException) — always build params via this.
     */
    private fun correctParams(parent: ViewGroup, width: Int,
                              height: Int): ViewGroup.LayoutParams =
        when (ParamsKind.forParent(parent is FrameLayout,
            parent is LinearLayout)) {
            ParamsKind.FRAME -> FrameLayout.LayoutParams(width, height)
            ParamsKind.LINEAR -> LinearLayout.LayoutParams(width, height)
            ParamsKind.GENERIC -> ViewGroup.LayoutParams(width, height)
        }

    private fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = Ui.dp(this@MainActivity, 24f)
        setPadding(p, Ui.dp(this@MainActivity, 40f), p, Ui.dp(this@MainActivity, 32f))
    }

    private fun LinearLayout.add(view: View, topDp: Float = 0f,
                                 gravity: Int = Gravity.CENTER_HORIZONTAL) {
        addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            this.gravity = gravity
            topMargin = Ui.dp(this@MainActivity, topDp)
        })
    }

    private fun LinearLayout.addFull(view: View, topDp: Float = 0f) {
        addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = Ui.dp(this@MainActivity, topDp) })
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.glass(this@MainActivity)
        val p = Ui.dp(this@MainActivity, 16f)
        setPadding(p, p, p, p)
    }

    private fun primaryButton(text: String, danger: Boolean = false,
                              onClick: () -> Unit): TextView =
        Ui.label(this, text, 16f, if (danger) Ui.TEXT else Ui.ON_PRIMARY,
            bold = true, gravity = Gravity.CENTER).apply {
            background = if (danger) Ui.danger(this@MainActivity)
                else Ui.primary(this@MainActivity)
            val v = Ui.dp(this@MainActivity, 17f)
            setPadding(v, v, v, v)
            isClickable = true
            Motion.pressable(this)
            setOnClickListener { onClick() }
        }

    private fun dot(color: Int): View = View(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        layoutParams = LinearLayout.LayoutParams(
            Ui.dp(this@MainActivity, 10f), Ui.dp(this@MainActivity, 10f))
    }

    // ---------- onboarding ----------
    private fun stepHeader(col: LinearLayout, step: OnboardingLogic.Step,
                           title: String) {
        col.add(Ui.label(this, OnboardingLogic.stepLabel(step), 12.5f,
            Ui.FAINT, bold = true), topDp = 8f, gravity = Gravity.START)
        col.add(Ui.label(this, title, 30f, Ui.TEXT, bold = true),
            topDp = 10f, gravity = Gravity.START)
    }

    private fun crashCard(col: LinearLayout) {
        CrashCapture.last(this)?.let { crash ->
            val card = card()
            card.addView(Ui.label(this, "Last crash", 14f, Ui.RED, bold = true))
            card.addView(Ui.label(this, CrashCapture.display(crash),
                11.5f, Ui.SUB).apply {
                setPadding(0, Ui.dp(this@MainActivity, 8f), 0, 0)
                setTextIsSelectable(true)
            })
            val dismiss = smallBtn("Dismiss") {
                CrashCapture.clear(this)
                card.visibility = View.GONE
            }
            card.addView(dismiss, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 12f)
            })
            col.addFull(card, topDp = 16f)
        }
    }

    private fun showWelcome() {
        currentScreen = "welcome"
        permChecks.clear()
        val col = column()
        col.add(CursorCharacterView(this, 84f), topDp = 36f)
        stepHeader(col, OnboardingLogic.Step.WELCOME, "Smart Dive")
        col.add(Ui.label(this,
            "Talk to your phone and watch the cursor do it — open apps, " +
                "tap, type, scroll and change settings by voice.\n" +
                "Free to use with your own Gemini API key. Setup takes a minute.",
            15.5f, Ui.SUB).apply { setLineSpacing(0f, 1.3f) },
            topDp = 14f, gravity = Gravity.START)
        col.addFull(primaryButton("Continue") { showApiKey() }, topDp = 32f)
        crashCard(col)
        taskCard(col)
        col.add(Ui.label(this,
            "Sessions end after 60 minutes. Password fields, permission " +
                "dialogs and the installer stay blocked.",
            12.5f, Ui.FAINT, gravity = Gravity.CENTER), topDp = 28f)
        setContentView(screen(col))
    }

    private fun showApiKey() {
        currentScreen = "apikey"
        permChecks.clear()
        val col = column()
        stepHeader(col, OnboardingLogic.Step.API_KEY, "Your free Gemini key")
        col.add(Ui.label(this,
            "Smart Dive thinks with Google Gemini Live, using your own " +
                "free key — so there is no account and nothing to pay us.",
            15f, Ui.SUB).apply { setLineSpacing(0f, 1.3f) },
            topDp = 12f, gravity = Gravity.START)
        keyField = EditText(this).apply {
            hint = if (GeminiKeyStore.hasKey(this@MainActivity))
                "Key saved — paste a new one to replace it"
            else "Paste your Gemini API key"
            setHintTextColor(Ui.FAINT)
            setTextColor(Ui.TEXT)
            textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            background = Ui.surfaceHigh(this@MainActivity, 14f)
            val p = Ui.dp(this@MainActivity, 14f)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 20f)
            }
        }
        col.addFull(keyField!!)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 10f)
            }
        }
        val paste = smallBtn("Paste") { pasteKeyFromClipboard() }
        paste.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = Ui.dp(this@MainActivity, 8f)
        }
        row.addView(paste)
        val getKey = smallBtn("Get a free key") {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://aistudio.google.com/apikey")))
            }.onFailure {
                Toast.makeText(this, "Open aistudio.google.com/apikey in your browser",
                    Toast.LENGTH_LONG).show()
            }
        }
        getKey.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(getKey)
        col.addFull(row)
        keyStatus = Ui.label(this, "", 14f, Ui.RED).apply {
            setPadding(0, Ui.dp(this@MainActivity, 14f), 0, 0)
            setLineSpacing(0f, 1.25f)
        }
        col.addFull(keyStatus!!)
        keyContinueBtn = primaryButton("Continue") { onKeyContinue() }
        col.addFull(keyContinueBtn!!, topDp = 16f)
        col.add(Ui.label(this,
            "Privacy: your screen and microphone are used only during a " +
                "session you start, and go to Google with your key. The key " +
                "stays encrypted on this phone.",
            12.5f, Ui.FAINT).apply { setLineSpacing(0f, 1.3f) },
            topDp = 24f, gravity = Gravity.START)
        setContentView(screen(col))
    }

    private fun pasteKeyFromClipboard() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val text = clipboard?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            keyStatus?.setTextColor(Ui.AMBER)
            keyStatus?.text = "Nothing on the clipboard. Copy your key first, then tap Paste."
        } else {
            keyField?.setText(text)
            keyField?.setSelection(text.length)
            keyStatus?.text = ""
        }
    }

    /** Validate with Google on a background thread, then save + advance. */
    private fun onKeyContinue() {
        if (validatingKey) return
        val typed = keyField?.text?.toString()?.trim().orEmpty()
        val candidate = typed.ifEmpty { GeminiKeyStore.load(this).orEmpty() }
        if (candidate.isEmpty()) {
            keyStatus?.setTextColor(Ui.RED)
            keyStatus?.text = KeyValidation.emptyKey().message
            return
        }
        validatingKey = true
        keyContinueBtn?.text = "Checking with Google…"
        keyStatus?.setTextColor(Ui.SUB)
        keyStatus?.text = "Checking your key…"
        Thread({
            val result = GeminiKeyValidator.validate(candidate)
            handler.post {
                validatingKey = false
                if (isFinishing || isDestroyed) return@post
                keyContinueBtn?.text = "Continue"
                if (result.ok) {
                    if (typed.isNotEmpty() &&
                        !GeminiKeyStore.save(this, candidate)) {
                        keyStatus?.setTextColor(Ui.RED)
                        keyStatus?.text =
                            "Key works, but it could not be saved on this phone. Try again."
                        return@post
                    }
                    Store.setGeminiModel(this, GeminiProtocol.DEFAULT_MODEL)
                    keyField?.setText("")
                    showPermissions(fromSetup = true)
                } else {
                    keyStatus?.setTextColor(Ui.RED)
                    keyStatus?.text = result.message
                }
            }
        }, "SmartDiveKeyCheck").apply { isDaemon = true; start() }
    }

    private fun permissionState(): OnboardingLogic.PermissionState =
        OnboardingLogic.PermissionState(
            accessibility = accessibilityOn(),
            overlay = Settings.canDrawOverlays(this),
            microphone = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
            notifications = checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED)

    private fun showPermissions(fromSetup: Boolean) {
        currentScreen = "permissions"
        permChecks.clear()
        val col = column()
        if (fromSetup) {
            stepHeader(col, OnboardingLogic.Step.PERMISSIONS, "Permissions")
        } else {
            featureHeader(col, "Permissions",
                "Tap a row to open the right settings page.")
        }
        col.add(Ui.label(this,
            "Smart Dive needs these to see the screen, show the cursor, " +
                "hear you and keep the session alive. Tap each row to turn it on.",
            15f, Ui.SUB).apply { setLineSpacing(0f, 1.3f) },
            topDp = 12f, gravity = Gravity.START)
        val card = card().apply {
            val p = Ui.dp(this@MainActivity, 4f)
            setPadding(p, p, p, p)
        }
        fun permRow(id: String, title: String, sub: String,
                    onTap: () -> Unit): LinearLayout {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val p = Ui.dp(this@MainActivity, 16f)
                setPadding(p, p, p, p)
                isClickable = true
                Motion.pressable(this)
                setOnClickListener { onTap() }
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(Ui.label(this, title, 16f, Ui.TEXT, bold = true))
            texts.addView(Ui.label(this, sub, 13f, Ui.SUB).apply {
                setPadding(0, Ui.dp(this@MainActivity, 4f), 0, 0)
            })
            row.addView(texts)
            val check = Ui.label(this, "○", 20f, Ui.AMBER, bold = true,
                gravity = Gravity.CENTER)
            permChecks[id] = check
            row.addView(check)
            return row
        }
        card.addView(permRow("accessibility", "Accessibility",
            "Lets Smart Dive see the screen and tap for you") {
            runCatching {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })
        card.addView(divider())
        card.addView(permRow("overlay", "Display over other apps",
            "Shows the cursor on top of other apps") {
            runCatching {
                startActivity(Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")))
            }.onFailure {
                runCatching {
                    startActivity(Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                }
            }
        })
        card.addView(divider())
        card.addView(permRow("microphone", "Microphone",
            "Hears your voice during a session") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),
                REQ_MIC)
        })
        card.addView(divider())
        card.addView(permRow("notifications", "Notifications",
            "Shows the running session so you can stop it") {
            requestNotifications()
        })
        col.addFull(card, topDp = 20f)
        permSummary = Ui.label(this, "", 14f, Ui.SUB).apply {
            setLineSpacing(0f, 1.3f)
        }
        col.addFull(permSummary!!, topDp = 16f)
        permStartBtn = primaryButton("Start") {
            Store.setSetupDone(this, true)
            showHome()
        }
        col.addFull(permStartBtn!!, topDp = 16f)
        setContentView(screen(col))
        refreshPermissions()
    }

    /** Live checklist: green check per granted permission. Polled by ticker. */
    private fun refreshPermissions() {
        if (currentScreen != "permissions") return
        val state = permissionState()
        val values = mapOf(
            "accessibility" to state.accessibility,
            "overlay" to state.overlay,
            "microphone" to state.microphone,
            "notifications" to state.notifications)
        for ((id, granted) in values) {
            permChecks[id]?.apply {
                text = if (granted) "✓" else "○"
                setTextColor(if (granted) Ui.GREEN else Ui.AMBER)
            }
        }
        permSummary?.text = state.summary()
        permSummary?.setTextColor(
            if (state.allGranted) Ui.GREEN else Ui.SUB)
        permStartBtn?.text = state.startLabel()
    }

    // ---------- home ----------
    private fun showHome() {
        currentScreen = "home"
        permChecks.clear()
        lastTranscriptText = null
        val col = column()

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(Ui.label(this, "Smart Dive", 19f, Ui.TEXT, bold = true)
            .apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.surfaceHigh(this@MainActivity, 999f)
            val hp = Ui.dp(this@MainActivity, 12f)
            val vp = Ui.dp(this@MainActivity, 7f)
            setPadding(hp, vp, hp, vp)
        }
        connDot = dot(Ui.GREEN)
        pill.addView(connDot)
        pillView = Ui.label(this, "Ready", 13f, Ui.TEXT, bold = true).apply {
            setPadding(Ui.dp(this@MainActivity, 8f), 0, 0, 0)
        }
        pill.addView(pillView)
        header.addView(pill)
        col.addFull(header)

        col.add(OrbView(this, 150f), topDp = 32f)
        statusTitle = Ui.label(this, "", 17f, Ui.TEXT, bold = true,
            gravity = Gravity.CENTER)
        col.add(statusTitle!!, topDp = 18f)
        statusSub = Ui.label(this, "", 13.5f, Ui.SUB, gravity = Gravity.CENTER)
        col.add(statusSub!!, topDp = 6f)
        timerView = Ui.label(this, "", 13f, Ui.FAINT, gravity = Gravity.CENTER)
        col.add(timerView!!, topDp = 4f)
        transcriptView = Ui.label(this, "", 18f, Ui.TEXT,
            gravity = Gravity.CENTER).apply { setLineSpacing(0f, 1.25f) }
        col.addFull(transcriptView!!, topDp = 18f)

        geminiButton = primaryButton("Start Gemini Live") {
            onGeminiStartStop()
        }
        col.addFull(geminiButton!!, topDp = 28f)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 10f)
            }
        }
        micCard = smallBtn("Mic") { onMic() }
        micCard!!.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = Ui.dp(this@MainActivity, 8f)
        }
        row.addView(micCard)
        sessionButton = smallBtn("Start session") { onStartStop() }
        sessionButton!!.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(sessionButton)
        col.addFull(row)

        crashCard(col)

        col.add(Ui.label(this, "EXPLORE", 11.5f, Ui.FAINT, bold = true),
            topDp = 28f, gravity = Gravity.START)
        val explore = card().apply {
            val p = Ui.dp(this@MainActivity, 4f)
            setPadding(p, p, p, p)
        }
        fun navRow(title: String, sub: String, screen: String): TextView =
            Ui.label(this, title + "\n" + sub, 15.5f, Ui.TEXT).apply {
                val p = Ui.dp(this@MainActivity, 16f)
                setPadding(p, p, p, p)
                isClickable = true
                Motion.pressable(this)
                setOnClickListener { openScreen(screen) }
            }
        explore.addView(navRow("Task log",
            "Complex tasks, steps and verification", "tasks"))
        explore.addView(divider())
        explore.addView(navRow("Skills",
            "Saved tasks, run by name", "skills"))
        explore.addView(divider())
        explore.addView(navRow("Scheduled tasks",
            "Kal 9 baje, har raat 10 baje", "schedules"))
        explore.addView(divider())
        explore.addView(navRow("Learned data & voice",
            "App maps, push to talk, alarms", "phase2settings"))
        explore.addView(divider())
        explore.addView(navRow("Learning & stats",
            "Mistakes, corrections, accuracy", "learning"))
        explore.addView(divider())
        explore.addView(navRow("Teach me",
            "Step-by-step guides", "teach"))
        explore.addView(divider())
        explore.addView(navRow("Settings",
            "API key, permissions, privacy", "settings"))
        col.addFull(explore, topDp = 10f)

        col.add(Ui.label(this, "SETTINGS", 11.5f, Ui.FAINT, bold = true),
            topDp = 28f, gravity = Gravity.START)
        val settings = card().apply {
            val p = Ui.dp(this@MainActivity, 4f)
            setPadding(p, p, p, p)
        }
        muteCard = toggleCard("Microphone", "") {
            Voice.setMuted(!Voice.muted)
            refresh()
        }
        settings.addView(muteCard)
        settings.addView(divider())
        liveCard = toggleCard("Live screen",
            "Stream screen frames to Gemini") { onLiveScreen() }
        settings.addView(liveCard)
        settings.addView(divider())
        controlsCard = toggleCard("Smart Dive controls", "") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        settings.addView(controlsCard)
        settings.addView(divider())
        settings.addView(Ui.label(this, "Session length        60 min",
            15.5f, Ui.TEXT).apply {
            val p = Ui.dp(this@MainActivity, 16f)
            setPadding(p, p, p, p)
        })
        settings.addView(divider())
        val langRow = Ui.label(this, "", 15.5f, Ui.TEXT).apply {
            val p = Ui.dp(this@MainActivity, 16f)
            setPadding(p, p, p, p)
            isClickable = true
            Motion.pressable(this)
            fun label() {
                val override = FeatureStore.languageOverride(this@MainActivity)
                text = "Reply language        " + when (override) {
                    null -> "Auto (" + FeatureStore.currentLanguage(
                        this@MainActivity).name.lowercase(Locale.US) + ")"
                    Lang.ENGLISH -> "English"
                    Lang.HINGLISH -> "Hinglish"
                    Lang.BHOJPURI -> "Bhojpuri"
                }
            }
            label()
            setOnClickListener {
                val next = when (FeatureStore.languageOverride(
                    this@MainActivity)) {
                    null -> Lang.ENGLISH
                    Lang.ENGLISH -> Lang.HINGLISH
                    Lang.HINGLISH -> Lang.BHOJPURI
                    Lang.BHOJPURI -> null
                }
                FeatureStore.setLanguageOverride(this@MainActivity, next)
                if (next != null) FeatureStore.setCurrentLanguage(
                    this@MainActivity, next)
                label()
            }
        }
        settings.addView(langRow)
        col.addFull(settings, topDp = 10f)

        val helpToggle = Ui.label(this, "Setup help", 14f, Ui.SUB,
            bold = true, gravity = Gravity.CENTER).apply {
            setPadding(0, Ui.dp(this@MainActivity, 20f), 0,
                Ui.dp(this@MainActivity, 6f))
            isClickable = true
            Motion.pressable(this)
            setOnClickListener {
                helpVisible = !helpVisible
                helpView?.visibility = if (helpVisible) View.VISIBLE else View.GONE
            }
        }
        col.add(helpToggle)
        helpView = Ui.label(this,
            "Samsung: Accessibility > Installed apps > Smart Dive " +
                "Controls > turn on the top switch. If Android blocks it: " +
                "App info > Allow restricted settings.\n\n" +
                "Live screen needs your consent every session. Frames go " +
                "to Google with your key only while it is on.",
            13f, Ui.FAINT, gravity = Gravity.CENTER).apply {
            visibility = View.GONE
        }
        col.add(helpView!!)
        col.add(Ui.label(this,
            "Password fields, permission dialogs and the installer stay blocked.",
            12.5f, Ui.FAINT, gravity = Gravity.CENTER), topDp = 20f)
        setContentView(screen(col))
        refresh()
    }

    // ---------- complex tasks ----------
    private fun taskCard(col: LinearLayout) {
        col.add(Ui.label(this, "COMPLEX TASK", 11.5f, Ui.FAINT, bold = true),
            topDp = 28f, gravity = Gravity.START)
        val c = card()
        c.addView(Ui.label(this,
            "Type a multi-step goal. Smart Dive plans it, acts step by " +
                "step with the cursor, verifies each step, and asks " +
                "before anything risky.", 13.5f, Ui.SUB))
        taskGoalField = field(
            "e.g. Settings me jaake battery percentage on karo")
        c.addView(taskGoalField)
        val run = primaryButton("Run task") { onRunTask() }
        c.addView(run, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@MainActivity, 12f) })
        taskStatusView = Ui.label(this, "", 14f, Ui.TEXT, bold = true)
            .apply { setPadding(0, Ui.dp(this@MainActivity, 14f), 0, 0) }
        c.addView(taskStatusView)
        taskLogView = Ui.label(this, "", 12.5f, Ui.SUB).apply {
            setPadding(0, Ui.dp(this@MainActivity, 8f), 0, 0)
            setLineSpacing(0f, 1.3f)
        }
        c.addView(taskLogView)
        taskConfirmRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 12f) }
        }
        val yes = smallBtn("Confirm") { TaskEngine.confirm(true); refresh() }
        yes.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = Ui.dp(this@MainActivity, 8f) }
        taskConfirmRow!!.addView(yes)
        val no = smallBtn("Cancel step") {
            TaskEngine.confirm(false); refresh() }
        no.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        taskConfirmRow!!.addView(no)
        c.addView(taskConfirmRow)
        taskStopBtn = smallBtn("Stop task") {
            TaskEngine.cancel(); refresh() }
        taskStopBtn!!.visibility = View.GONE
        c.addView(taskStopBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@MainActivity, 10f) })
        col.addFull(c, topDp = 10f)
    }

    private fun onRunTask() {
        val goal = taskGoalField?.text?.toString()?.trim().orEmpty()
        if (goal.isEmpty()) {
            Toast.makeText(this, "Type a goal first", Toast.LENGTH_SHORT).show()
            return
        }
        if (!GeminiKeyStore.hasKey(this) &&
            Speed.fastPathPlan(goal) == null) {
            Toast.makeText(this, "Add your Gemini API key in Settings first",
                Toast.LENGTH_LONG).show()
            return
        }
        if (TaskEngine.executor == null) {
            ClaudeForeground.start(this, stay = true)
            Toast.makeText(this, "Starting session, then the task",
                Toast.LENGTH_SHORT).show()
            awaitSessionThen { startTaskNow(goal) }
        } else startTaskNow(goal)
    }

    /** Run [block] as soon as the session executor is wired
     *  (polls every 50ms, ~3s ceiling) instead of a fixed 1500ms
     *  task-start delay. On timeout the block still runs so the
     *  existing error path reports honestly. */
    private fun awaitSessionThen(attemptsLeft: Int = 60,
                                 block: () -> Unit) {
        if (TaskEngine.executor != null || attemptsLeft <= 0) {
            block(); return
        }
        handler.postDelayed(
            { awaitSessionThen(attemptsLeft - 1, block) }, 50)
    }

    private fun startTaskNow(goal: String) {
        val r = TaskEngine.start(this, goal)
        if (!r.optBoolean("ok")) {
            Toast.makeText(this, r.optString("error", "Could not start task"),
                Toast.LENGTH_LONG).show()
        }
        refresh()
    }

    // ---------- Phase 2: skills, schedules, learned data ----------

    private fun runSkillUi(skill: Phase2.Skill) {
        if (!GeminiKeyStore.hasKey(this) &&
            Speed.fastPathPlan(skill.goal) == null) {
            Toast.makeText(this, "Add your Gemini API key first",
                Toast.LENGTH_LONG).show()
            return
        }
        if (TaskEngine.executor == null) {
            ClaudeForeground.start(this, stay = true)
            Toast.makeText(this, "Starting session, then the skill",
                Toast.LENGTH_SHORT).show()
            awaitSessionThen {
                val r = Phase2Store.runSkill(this, skill)
                if (!r.optBoolean("ok")) Toast.makeText(this,
                    r.optString("error", "Could not run skill"),
                    Toast.LENGTH_LONG).show()
                showHome()
            }
        } else {
            val r = Phase2Store.runSkill(this, skill)
            if (!r.optBoolean("ok")) Toast.makeText(this,
                r.optString("error", "Could not run skill"),
                Toast.LENGTH_LONG).show()
            showHome()
        }
    }

    private fun showSkills() {
        currentScreen = "skills"
        val col = column()
        featureHeader(col, "Skills",
            "Saved tasks you can re-run by name. A skill reuses its " +
                "last successful plan after checking it still fits the " +
                "current screen (no fixed tap positions), and re-plans " +
                "when it does not — " +
                "and risky steps still ask first. Say a name plus " +
                "\"chalao\" to run one by voice.")
        val renameField = field("New name (for Rename below)")
        col.addFull(renameField, topDp = 16f)
        val skills = Phase2Store.skills(this)
        if (skills.isEmpty()) {
            val c = card()
            c.addView(Ui.label(this,
                "No skills yet. Finish a complex task, then say " +
                    "\"isko morning routine naam se save karo\" or save " +
                    "it from the Task log.", 14f, Ui.SUB)
                .apply { setLineSpacing(0f, 1.35f) })
            col.addFull(c, topDp = 16f)
        }
        for (skill in skills) {
            val c = card()
            c.addView(Ui.label(this, skill.name, 16f, Ui.TEXT, bold = true))
            c.addView(Ui.label(this,
                skill.goal + "\n" + skill.stepTitles.size + " steps" +
                    (if (skill.appHints.isNotEmpty())
                        " · " + skill.appHints.joinToString(", ") else "") +
                    " · run " + skill.runCount + " times",
                13f, Ui.SUB).apply {
                setPadding(0, Ui.dp(this@MainActivity, 6f), 0, 0)
                setLineSpacing(0f, 1.35f)
            })
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = Ui.dp(this@MainActivity, 12f) }
            }
            fun rowBtn(text: String, onTap: () -> Unit): TextView =
                smallBtn(text, onTap).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = Ui.dp(this@MainActivity, 8f) }
                }
            row.addView(rowBtn("Run") { runSkillUi(skill) })
            row.addView(rowBtn("Rename") {
                val newName = renameField.text.toString().trim()
                if (newName.isEmpty()) {
                    Toast.makeText(this, "Type the new name above first",
                        Toast.LENGTH_SHORT).show()
                } else if (Phase2Store.renameSkill(this, skill.name,
                        newName)) {
                    Toast.makeText(this, "Renamed", Toast.LENGTH_SHORT)
                        .show()
                    showSkills()
                } else Toast.makeText(this,
                    "That name is invalid or already used",
                    Toast.LENGTH_LONG).show()
            })
            row.addView(smallBtn("Delete") {
                Phase2Store.deleteSkill(this, skill.name)
                Toast.makeText(this, "Skill deleted", Toast.LENGTH_SHORT)
                    .show()
                showSkills()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            c.addView(row)
            col.addFull(c, topDp = 12f)
        }
        setContentView(screen(col))
    }

    private fun showSchedules() {
        currentScreen = "schedules"
        val col = column()
        featureHeader(col, "Scheduled tasks",
            "Say or type when and what, in Hinglish, Hindi or English. " +
                "When the time comes you get a notification and the task " +
                "runs through the same planner — send/delete/pay steps " +
                "still wait for your confirmation, never auto-send.")
        val c = card()
        val phraseField = field(
            "e.g. har raat 10 baje brightness kam karo")
        c.addView(phraseField)
        val add = primaryButton("Schedule") {
            val phrase = phraseField.text.toString().trim()
            if (phrase.isEmpty()) {
                Toast.makeText(this, "Type a schedule first",
                    Toast.LENGTH_SHORT).show()
            } else {
                val (schedule, error) =
                    Phase2Store.createSchedule(this, phrase)
                Toast.makeText(this,
                    schedule?.let { "Scheduled: " + it.label() } ?: error,
                    Toast.LENGTH_LONG).show()
                if (schedule != null) showSchedules()
            }
        }
        c.addView(add, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@MainActivity, 12f) })
        if (!Phase2Alarms.canExact(this)) {
            c.addView(Ui.label(this,
                "Exact alarms are not allowed for this app, so Android " +
                    "may run scheduled tasks a few minutes late. Allow " +
                    "exact alarms for on-time runs.", 13f, Ui.AMBER)
                .apply {
                    setPadding(0, Ui.dp(this@MainActivity, 12f), 0, 0)
                    setLineSpacing(0f, 1.35f)
                })
            val exactBtn = smallBtn("Allow exact alarms") {
                runCatching {
                    startActivity(Intent(
                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:$packageName")))
                }
            }
            c.addView(exactBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 10f) })
        }
        col.addFull(c, topDp = 16f)
        val schedules = Phase2Store.schedules(this)
        if (schedules.isEmpty()) {
            val empty = card()
            empty.addView(Ui.label(this, "No scheduled tasks yet.",
                14f, Ui.SUB))
            col.addFull(empty, topDp = 12f)
        }
        for (schedule in schedules) {
            val sc = card()
            sc.addView(Ui.label(this, schedule.label(), 15f, Ui.TEXT,
                bold = true).apply { setLineSpacing(0f, 1.35f) })
            sc.addView(Ui.label(this,
                if (schedule.exact) "Exact alarm"
                else "Inexact alarm (may run a few minutes late)",
                12.5f, Ui.SUB).apply {
                setPadding(0, Ui.dp(this@MainActivity, 6f), 0, 0)
            })
            val cancel = smallBtn("Cancel") {
                Phase2Alarms.cancel(this, schedule)
                Phase2Store.deleteSchedule(this, schedule.id)
                Toast.makeText(this, "Schedule cancelled",
                    Toast.LENGTH_SHORT).show()
                showSchedules()
            }
            sc.addView(cancel, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 10f) })
            col.addFull(sc, topDp = 12f)
        }
        setContentView(screen(col))
    }

    private fun showPhase2Settings() {
        currentScreen = "phase2settings"
        val col = column()
        featureHeader(col, "Learned data & voice",
            "What is learned on this phone, and how voice starts.")
        val mapCard = card()
        mapCard.addView(Ui.label(this, "App maps", 16f, Ui.TEXT,
            bold = true))
        mapCard.addView(Ui.label(this,
            Phase2Store.appMapCount(this).toString() +
                " learned element locations. Only element labels, " +
                "descriptions and relative positions are stored on this " +
                "phone — never message or screen content. Learned spots " +
                "are verified on the live screen before any tap and " +
                "forgotten when they move.", 13.5f, Ui.SUB).apply {
            setPadding(0, Ui.dp(this@MainActivity, 8f), 0, 0)
            setLineSpacing(0f, 1.35f)
        })
        var armed = false
        val clearBtn = smallBtn("Clear learned data") { }
        clearBtn.setOnClickListener {
            if (!armed) {
                armed = true
                clearBtn.text = "Tap again to clear learned data"
            } else {
                Phase2Store.clearAppMap(this)
                Toast.makeText(this, "Learned data cleared",
                    Toast.LENGTH_SHORT).show()
                showPhase2Settings()
            }
        }
        mapCard.addView(clearBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@MainActivity, 12f) })
        col.addFull(mapCard, topDp = 16f)

        val voiceCard = card()
        voiceCard.addView(Ui.label(this, "Push to talk (no wake word)",
            16f, Ui.TEXT, bold = true))
        voiceCard.addView(Ui.label(this, Phase2.WAKE_WORD_NOTE,
            13.5f, Ui.SUB).apply {
            setPadding(0, Ui.dp(this@MainActivity, 8f), 0, 0)
            setLineSpacing(0f, 1.35f)
        })
        val talkBtn = smallBtn("Push to talk now") { onMic() }
        voiceCard.addView(talkBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@MainActivity, 12f) })
        col.addFull(voiceCard, topDp = 12f)

        val alarmCard = card()
        alarmCard.addView(Ui.label(this, "Scheduled task alarms",
            16f, Ui.TEXT, bold = true))
        alarmCard.addView(Ui.label(this,
            if (Phase2Alarms.canExact(this))
                "Exact alarms allowed: scheduled tasks run on time."
            else "Exact alarms not allowed: Android may run scheduled " +
                "tasks a few minutes late.", 13.5f, Ui.SUB).apply {
            setPadding(0, Ui.dp(this@MainActivity, 8f), 0, 0)
            setLineSpacing(0f, 1.35f)
        })
        if (!Phase2Alarms.canExact(this)) {
            val exactBtn = smallBtn("Allow exact alarms") {
                runCatching {
                    startActivity(Intent(
                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:$packageName")))
                }
            }
            alarmCard.addView(exactBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 10f) })
        }
        col.addFull(alarmCard, topDp = 12f)
        setContentView(screen(col))
    }

    private fun showTasks() {
        currentScreen = "tasks"
        val col = column()
        featureHeader(col, "Task log",
            "Planner, executor and verifier steps for complex tasks. " +
                "Stored only on this phone.")
        val c = card()
        val status = TaskEngine.statusJson()
        c.addView(Ui.label(this,
            "Phase: " + status.optString("phase") +
                if (status.optString("goal").isNotEmpty())
                    "\nGoal: " + status.optString("goal") else "",
            14.5f, Ui.TEXT, bold = true))
        val entries = TaskEngine.log()
        c.addView(Ui.label(this,
            if (entries.isEmpty()) "No task run yet in this session."
            else entries.joinToString("\n") { "• " + it.text },
            13f, Ui.SUB).apply {
            setPadding(0, Ui.dp(this@MainActivity, 12f), 0, 0)
            setLineSpacing(0f, 1.35f)
        })
        col.addFull(c, topDp = 16f)
        val traces = Store.taskTraces(this)
        if (traces.length() > 0) {
            col.add(Ui.label(this, "RECENT TASKS", 11.5f, Ui.FAINT,
                bold = true), topDp = 24f, gravity = Gravity.START)
            val skillNameField = field("Skill name, e.g. morning routine")
            col.addFull(skillNameField, topDp = 10f)
            for (i in traces.length() - 1 downTo 0) {
                val t = traces.optJSONObject(i) ?: continue
                val tc = card()
                tc.addView(Ui.label(this,
                    (if (t.optBoolean("success")) "Done: " else "Stopped: ") +
                        t.optString("goal"),
                    13.5f, Ui.SUB).apply { setLineSpacing(0f, 1.35f) })
                if (t.optBoolean("success")) {
                    val save = smallBtn("Save as skill") {
                        val name = skillNameField.text.toString().trim()
                        if (name.isEmpty()) {
                            Toast.makeText(this,
                                "Type a skill name above first",
                                Toast.LENGTH_SHORT).show()
                        } else {
                            val skill = Phase2Store.saveSkillFromTrace(
                                this, name, t)
                            Toast.makeText(this,
                                if (skill != null)
                                    "Saved skill: " + skill.name
                                else "That skill name is invalid",
                                Toast.LENGTH_LONG).show()
                            if (skill != null) showSkills()
                        }
                    }
                    tc.addView(save, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = Ui.dp(this@MainActivity, 10f) })
                }
                col.addFull(tc, topDp = 10f)
            }
        }
        setContentView(screen(col))
    }

    // ---------- settings / privacy / about ----------
    private fun showSettings() {
        currentScreen = "settings"
        permChecks.clear()
        val col = column()
        featureHeader(col, "Settings", "Your key, your phone, your rules.")

        col.add(Ui.label(this, "GEMINI API KEY", 11.5f, Ui.FAINT, bold = true),
            topDp = 24f, gravity = Gravity.START)
        val keyCard = card()
        keyCard.addView(Ui.label(this,
            if (GeminiKeyStore.hasKey(this)) "Key saved (encrypted on this phone)"
            else "No key saved",
            15f, Ui.TEXT, bold = true))
        keyCard.addView(Ui.label(this,
            "Model: " + Store.geminiModel(this) +
                ". Free key: aistudio.google.com/apikey",
            13f, Ui.SUB).apply {
            setPadding(0, Ui.dp(this@MainActivity, 6f), 0, 0)
        })
        keyField = EditText(this).apply {
            hint = "New Gemini API key"
            setHintTextColor(Ui.FAINT)
            setTextColor(Ui.TEXT)
            textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            background = Ui.surfaceHigh(this@MainActivity, 14f)
            val p = Ui.dp(this@MainActivity, 14f)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 14f)
            }
        }
        keyCard.addView(keyField)
        keyStatus = Ui.label(this, "", 14f, Ui.RED).apply {
            setPadding(0, Ui.dp(this@MainActivity, 10f), 0, 0)
        }
        keyCard.addView(keyStatus)
        val keyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 10f)
            }
        }
        val paste = smallBtn("Paste") { pasteKeyFromClipboard() }
        paste.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = Ui.dp(this@MainActivity, 8f)
        }
        keyRow.addView(paste)
        val change = smallBtn("Change key") { onChangeKey() }
        change.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = Ui.dp(this@MainActivity, 8f)
        }
        keyRow.addView(change)
        val remove = smallBtn("Remove key") {
            GeminiLive.stop()
            GeminiKeyStore.clear(this)
            Store.setSetupDone(this, false)
            Toast.makeText(this, "Key removed", Toast.LENGTH_SHORT).show()
            showSettings()
        }
        remove.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        keyRow.addView(remove)
        keyCard.addView(keyRow)
        val modelBtn = smallBtn("Model: " + Store.geminiModel(this)) {
            val models = GeminiProtocol.MODELS
            val next = models[(models.indexOf(Store.geminiModel(this)) + 1) %
                models.size]
            Store.setGeminiModel(this, next)
            Toast.makeText(this, "Gemini model: $next", Toast.LENGTH_SHORT).show()
            showSettings()
        }
        keyCard.addView(modelBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@MainActivity, 10f)
        })
        col.addFull(keyCard, topDp = 10f)

        val nav = card().apply {
            val p = Ui.dp(this@MainActivity, 4f)
            setPadding(p, p, p, p)
        }
        fun navRow(title: String, sub: String, onTap: () -> Unit): TextView =
            Ui.label(this, title + "\n" + sub, 15.5f, Ui.TEXT).apply {
                val p = Ui.dp(this@MainActivity, 16f)
                setPadding(p, p, p, p)
                isClickable = true
                Motion.pressable(this)
                setOnClickListener { onTap() }
            }
        nav.addView(navRow("Re-run setup",
            "Welcome, API key and permissions again") { showWelcome() })
        nav.addView(divider())
        nav.addView(navRow("Permissions",
            "Accessibility, overlay, microphone, notifications") {
            showPermissions(fromSetup = false)
        })
        nav.addView(divider())
        nav.addView(navRow("Privacy",
            "What leaves this phone, and when") { showPrivacy() })
        nav.addView(divider())
        nav.addView(navRow("About",
            "Version and open-source credits") { showAbout() })
        col.addFull(nav, topDp = 20f)
        setContentView(screen(col))
    }

    private fun onChangeKey() {
        if (validatingKey) return
        val candidate = keyField?.text?.toString()?.trim().orEmpty()
        if (candidate.isEmpty()) {
            keyStatus?.setTextColor(Ui.RED)
            keyStatus?.text = KeyValidation.emptyKey().message
            return
        }
        validatingKey = true
        keyStatus?.setTextColor(Ui.SUB)
        keyStatus?.text = "Checking your key with Google…"
        Thread({
            val result = GeminiKeyValidator.validate(candidate)
            handler.post {
                validatingKey = false
                if (isFinishing || isDestroyed) return@post
                if (result.ok && GeminiKeyStore.save(this, candidate)) {
                    keyField?.setText("")
                    Toast.makeText(this, "Key saved", Toast.LENGTH_SHORT).show()
                    showSettings()
                } else {
                    keyStatus?.setTextColor(Ui.RED)
                    keyStatus?.text = if (result.ok)
                        "Key works, but it could not be saved on this phone. Try again."
                    else result.message
                }
            }
        }, "SmartDiveKeyCheck").apply { isDaemon = true; start() }
    }

    private fun showPrivacy() {
        currentScreen = "privacy"
        permChecks.clear()
        val col = column()
        featureHeader(col, "Privacy", "Plain words, no fine print tricks.")
        val body = card()
        body.addView(Ui.label(this,
            "• No account, no sign-in, no Smart Dive server. There is " +
                "nothing of ours for your data to go to.\n\n" +
                "• Your Gemini API key is encrypted on this phone " +
                "(Android Keystore) and sent only to Google as a header.\n\n" +
                "• Microphone audio streams to Google Gemini Live only " +
                "during a session you start. Stop ends it.\n\n" +
                "• Screen text is read on the phone so the cursor can " +
                "act. Screen frames go to Google only while Live Screen " +
                "is on, with your consent each session.\n\n" +
                "• Password fields, permission dialogs, the installer " +
                "and the lock screen are blocked — the AI cannot tap them.\n\n" +
                "• Learning records, corrections, memory notes and " +
                "routines stay in this app's private storage. Backup is off.\n\n" +
                "• Free-tier Gemini data may be used by Google to improve " +
                "its products, under Google's terms for your key.",
            14.5f, Ui.SUB).apply { setLineSpacing(0f, 1.35f) })
        col.addFull(body, topDp = 20f)
        setContentView(screen(col))
    }

    private fun showAbout() {
        currentScreen = "about"
        permChecks.clear()
        val col = column()
        col.add(CursorCharacterView(this, 64f), topDp = 12f,
            gravity = Gravity.START)
        featureHeader(col, "About Smart Dive",
            "Version " + BuildConfig.VERSION_NAME)
        val body = card()
        body.addView(Ui.label(this,
            "Talk to your phone and watch the cursor do it. Smart Dive " +
                "runs Gemini Live with your own free API key, entirely " +
                "from this phone — no account, no server.\n\n" +
                "Smart Dive is a fork of Joyride by fun.inc " +
                "(github.com/fundotinc/joyride), used under the MIT " +
                "License. The cursor, accessibility hands and window " +
                "guards come from that project; the Gemini brain, local " +
                "voice, learning and setup are new.\n\n" +
                "MIT License: permission is granted, free of charge, to " +
                "use, copy, modify and distribute this software, provided " +
                "the copyright and permission notices are kept. The " +
                "software is provided \"as is\", without warranty of any kind.\n\n" +
                "Not affiliated with Google or fun.inc.",
            14.5f, Ui.SUB).apply { setLineSpacing(0f, 1.35f) })
        col.addFull(body, topDp = 20f)
        setContentView(screen(col))
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(Ui.BORDER)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, Ui.dp(this@MainActivity, 1f))
        ).apply {
            marginStart = Ui.dp(this@MainActivity, 16f)
            marginEnd = Ui.dp(this@MainActivity, 16f)
        }
    }

    // ---------- Gemini Live ----------
    private fun toggleCard(title: String, sub: String,
                           onClick: () -> Unit): TextView =
        Ui.label(this, "", 15.5f, Ui.TEXT).apply {
            val p = Ui.dp(this@MainActivity, 16f)
            setPadding(p, p, p, p)
            isClickable = true
            Motion.pressable(this)
            setOnClickListener { onClick() }
            tag = title to sub
        }

    private fun setToggle(view: TextView?, state: String, stateColor: Int) {
        view ?: return
        @Suppress("UNCHECKED_CAST")
        val pair = view.tag as Pair<String, String>
        val title = pair.first
        val sub = pair.second
        val dotChar = "●"
        view.text = buildString {
            append(title)
            append("    ")
            append(dotChar).append(' ').append(state)
            if (sub.isNotEmpty()) append('\n').append(sub)
        }
        // Colour the state dot via a span over its position.
        val dotAt = view.text.indexOf(dotChar)
        if (dotAt >= 0) {
            val span = android.text.SpannableString(view.text)
            span.setSpan(android.text.style.ForegroundColorSpan(stateColor),
                dotAt, dotAt + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (sub.isNotEmpty()) {
                val subAt = view.text.lastIndexOf(sub)
                if (subAt >= 0) span.setSpan(
                    android.text.style.ForegroundColorSpan(Ui.FAINT),
                    subAt, subAt + sub.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            view.text = span
        }
    }

    private fun onLiveScreen() {
        if (!accessibilityOn()) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        requestNotifications()
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            Toast.makeText(this, "Screen capture unavailable on this phone",
                Toast.LENGTH_LONG).show()
            return
        }
        @Suppress("DEPRECATION")
        startActivityForResult(manager.createScreenCaptureIntent(), REQ_PROJECTION)
    }


    private fun featureHeader(col: LinearLayout, title: String, sub: String) {
        val back = Ui.label(this, "Back", 14f, Ui.SUB, bold = true).apply {
            setPadding(0, Ui.dp(this@MainActivity, 8f),
                Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 8f))
            isClickable = true
            Motion.pressable(this)
            setOnClickListener { showHome() }
        }
        col.add(back, gravity = Gravity.START)
        col.add(Ui.label(this, title, 28f, Ui.TEXT, bold = true),
            topDp = 12f, gravity = Gravity.START)
        if (sub.isNotEmpty()) col.add(Ui.label(this, sub, 13.5f, Ui.SUB),
            topDp = 6f, gravity = Gravity.START)
    }

    private fun field(hint: String, multi: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            setHintTextColor(Ui.FAINT)
            setTextColor(Ui.TEXT)
            textSize = 15.5f
            background = Ui.surfaceHigh(this@MainActivity, 14f)
            val p = Ui.dp(this@MainActivity, 14f)
            setPadding(p, p, p, p)
            if (multi) {
                inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 5
                gravity = Gravity.TOP
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 12f)
            }
        }

    private fun smallBtn(text: String, onClick: () -> Unit): TextView =
        Ui.label(this, text, 14.5f, Ui.TEXT, bold = true,
            gravity = Gravity.CENTER).apply {
            background = Ui.surfaceHigh(this@MainActivity, 14f)
            val v = Ui.dp(this@MainActivity, 13f)
            setPadding(v, v, v, v)
            isClickable = true
            Motion.pressable(this)
            setOnClickListener { onClick() }
        }

    private fun showLearning() {
        currentScreen = "learning"
        val col = column()
        featureHeader(col, "Learning & stats",
            "Every action is recorded on this phone. Corrections are " +
                "yours to review, disable or delete. Risky actions are " +
                "logged only, never auto-learned.")
        val stats = FeatureStore.stats(this)
        val c = card()
        fun statLine(label: String, value: String) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, Ui.dp(this@MainActivity, 6f), 0,
                    Ui.dp(this@MainActivity, 6f))
            }
            row.addView(Ui.label(this, label, 15f, Ui.SUB).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(Ui.label(this, value, 15f, Ui.TEXT, bold = true))
            c.addView(row)
        }
        statLine("Actions", stats.total.toString())
        statLine("Success rate",
            String.format(Locale.US, "%.0f%%", stats.successRate * 100))
        statLine("Wrong actions",
            String.format(Locale.US, "%.0f%%", stats.wrongRate * 100))
        statLine("Average time", stats.avgLatencyMs.toString() + " ms")
        statLine("Gemini Live", GeminiLive.state.name.lowercase(Locale.US))
        statLine("Session", if (ClaudeForeground.active != null)
            "Running" else "Off")
        if (stats.failuresByType.isNotEmpty()) {
            statLine("Failures", stats.failuresByType.entries
                .joinToString(", ") { it.key + " " + it.value })
        }
        col.addFull(c, topDp = 20f)

        val rules = FeatureStore.rules(this)
        col.add(Ui.label(this, "CORRECTION RULES", 11.5f, Ui.FAINT,
            bold = true), topDp = 28f, gravity = Gravity.START)
        if (rules.isEmpty()) {
            col.add(Ui.label(this,
                "None yet. Say \"wrong tap\" after a wrong tap and " +
                    "the app will learn a correction.",
                14f, Ui.SUB), topDp = 10f, gravity = Gravity.START)
        }
        for (rule in rules) {
            val rc = card()
            rc.addView(Ui.label(this,
                rule.target.ifBlank { "(tap)" } + "  →  " +
                    rule.preferredText.ifBlank { "offset " +
                        rule.dx + "," + rule.dy },
                15f, Ui.TEXT, bold = true))
            rc.addView(Ui.label(this,
                rule.app + "  •  " + if (rule.enabled) "On" else "Off",
                13f, Ui.SUB).apply {
                setPadding(0, Ui.dp(this@MainActivity, 6f), 0, 0)
            })
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val toggle = smallBtn(if (rule.enabled) "Disable" else "Enable") {
                FeatureStore.setRuleEnabled(this, rule.id, !rule.enabled)
                showLearning()
            }
            toggle.layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = Ui.dp(this@MainActivity, 8f)
                topMargin = Ui.dp(this@MainActivity, 12f)
            }
            row.addView(toggle)
            val delete = smallBtn("Delete") {
                FeatureStore.deleteRule(this, rule.id)
                showLearning()
            }
            delete.layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                topMargin = Ui.dp(this@MainActivity, 12f)
            }
            row.addView(delete)
            rc.addView(row)
            col.addFull(rc, topDp = 10f)
        }

        val mistakes = FeatureStore.records(this)
            .filter { it.wrong || !it.ok }.takeLast(10).reversed()
        if (mistakes.isNotEmpty()) {
            col.add(Ui.label(this, "RECENT MISTAKES", 11.5f, Ui.FAINT,
                bold = true), topDp = 28f, gravity = Gravity.START)
            for (m in mistakes) {
                col.add(Ui.label(this,
                    m.action + "  •  " + m.intended +
                        if (m.errorType.isNotEmpty())
                            "  •  " + m.errorType else "",
                    13.5f, Ui.SUB), topDp = 8f, gravity = Gravity.START)
            }
        }
        setContentView(screen(col))
    }

    private fun showTeach() {
        currentScreen = "teach"
        val col = column()
        // Teach guides default to English; Hinglish/Bhojpuri only when
        // the user explicitly chose that reply language.
        val lang = FeatureStore.languageOverride(this) ?: Lang.ENGLISH
        featureHeader(col, "Teach me",
            "Step by step. Or just say: " +
                "\"teach me how to start Gemini Live\".")
        for (guide in Teach.guides) {
            val c = card()
            c.addView(Ui.label(this,
                guide.topic.replaceFirstChar {
                    it.uppercase(Locale.ROOT) },
                16f, Ui.TEXT, bold = true))
            c.addView(Ui.label(this, Teach.render(guide, lang),
                14.5f, Ui.SUB).apply {
                setPadding(0, Ui.dp(this@MainActivity, 10f), 0, 0)
                setLineSpacing(0f, 1.3f)
            })
            val show = smallBtn("Show me") { openScreen(guide.screen) }
            c.addView(show, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@MainActivity, 12f)
            })
            col.addFull(c, topDp = 12f)
        }
        col.add(Ui.label(this,
            "Something harder? Start Gemini Live and ask — it will " +
                "teach you step by step.",
            13f, Ui.FAINT), topDp = 20f, gravity = Gravity.START)
        setContentView(screen(col))
    }

    // ---------- session actions ----------
    private fun onGeminiStartStop() {
        if (GeminiLive.active) {
            GeminiLive.stop()
            refresh()
            return
        }
        if (!GeminiKeyStore.hasKey(this)) {
            Toast.makeText(this, "Add your free Gemini API key first",
                Toast.LENGTH_LONG).show()
            showApiKey()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            pendingGeminiStart = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        startGemini()
    }

    private fun startGemini() {
        if (ClaudeForeground.active == null) {
            if (!accessibilityOn()) {
                Toast.makeText(this, "Turn on Smart Dive controls first",
                    Toast.LENGTH_LONG).show()
                showPermissions(fromSetup = false)
                return
            }
            // One tap total: session auto-starts, then Gemini connects.
            Toast.makeText(this, "Starting session…", Toast.LENGTH_SHORT).show()
            requestNotifications()
            ClaudeForeground.start(this, stay = true)
            handler.postDelayed(object : Runnable {
                var left = 40
                override fun run() {
                    if (ClaudeForeground.active != null || --left <= 0)
                        startGeminiNow()
                    else handler.postDelayed(this, 50)
                }
            }, 50)
        } else {
            startGeminiNow()
        }
        refresh()
    }

    private fun startGeminiNow() {
        if (!GeminiLive.start(this)) {
            Toast.makeText(this, GeminiLive.lastError, Toast.LENGTH_LONG).show()
        }
        refresh()
    }

    private fun onStartStop() {
        if (ClaudeForeground.active != null) {
            GeminiLive.stop()
            ClaudeForeground.stop(this)
            handler.postDelayed({ refresh() }, 350)
        } else if (accessibilityOn()) {
            requestNotifications()
            ClaudeForeground.start(this, stay = true)
        } else {
            showPermissions(fromSetup = false)
        }
        refresh()
    }

    private fun handleAutostart(intent: Intent?) {
        val pushToTalk = intent?.getBooleanExtra("push_to_talk", false) == true
        intent?.removeExtra("push_to_talk")
        if (intent?.getBooleanExtra("autostart", false) != true) {
            if (pushToTalk) onMic()
            return
        }
        intent.removeExtra("autostart")
        if (ClaudeForeground.active == null) {
            if (accessibilityOn()) {
                requestNotifications()
                ClaudeForeground.start(this, stay = true)
            } else {
                showPermissions(fromSetup = false)
                return
            }
        }
        if (pushToTalk) handler.postDelayed({ onMic() }, 250)
    }

    private fun onMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        when (Phase2.pushToTalkAction(true, Voice.muted,
                ClaudeForeground.active != null, Voice.listening)) {
            Phase2.PttAction.MUTED -> {
                Toast.makeText(this, "Microphone is muted",
                    Toast.LENGTH_SHORT).show()
                return
            }
            Phase2.PttAction.STOP_LISTENING -> {
                Voice.stopListening()
                refresh()
                return
            }
            else -> Unit
        }
        if (ClaudeForeground.active == null) {
            if (!accessibilityOn()) {
                showPermissions(fromSetup = false)
                return
            }
            requestNotifications()
            ClaudeForeground.start(this, stay = true)
        }
        if (!Voice.listen(this)) {
            Toast.makeText(this, Voice.lastError, Toast.LENGTH_LONG).show()
        }
        refresh()
    }

    @Deprecated("deprecated")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PROJECTION) return
        if (resultCode == RESULT_OK && data != null) {
            ClaudeForeground.startLive(this, resultCode, data)
            Toast.makeText(this, "Live screen starting", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Live screen consent denied",
                Toast.LENGTH_LONG).show()
        }
        refresh()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                if (pendingGeminiStart) {
                    pendingGeminiStart = false
                    startGemini()
                } else if (currentScreen == "home") onMic()
            } else {
                pendingGeminiStart = false
                if (currentScreen == "home") Toast.makeText(this,
                    "Microphone permission denied", Toast.LENGTH_LONG).show()
            }
        }
        refresh()
    }

    private fun requestNotifications() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQ_NOTIFICATIONS)
        }
    }

    private fun accessibilityOn(): Boolean {
        if (SkydiveWindows.instance != null) return true
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val component = ComponentName(this, SkydiveWindows::class.java)
        return enabled.split(':').any {
            ComponentName.unflattenFromString(it) == component
        }
    }

    // ---------- live refresh ----------
    private fun refresh() {
        if (currentScreen == "permissions") {
            refreshPermissions()
            return
        }
        if (currentScreen != "home") return
        if (statusTitle == null) return
        val controls = accessibilityOn()
        val session = ClaudeForeground.active
        val remaining = ClaudeForeground.sessionEndsAt - System.currentTimeMillis()
        val geminiLive = GeminiLive.state == GeminiLive.State.LIVE ||
            GeminiLive.state == GeminiLive.State.LISTENING ||
            GeminiLive.state == GeminiLive.State.SPEAKING
        val (pillColor, pillText) = Ui.pillState(
            session = session != null,
            geminiLive = geminiLive,
            geminiError = GeminiLive.state == GeminiLive.State.ERROR,
            controls = controls,
            remainingMs = remaining)
        pillView?.text = pillText
        connDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(pillColor)
        }
        statusTitle?.text = when {
            GeminiLive.state == GeminiLive.State.LISTENING ||
                GeminiLive.state == GeminiLive.State.LIVE -> "Listening"
            GeminiLive.state == GeminiLive.State.SPEAKING -> "Speaking"
            GeminiLive.state == GeminiLive.State.CONNECTING -> "Connecting"
            GeminiLive.state == GeminiLive.State.ERROR -> "Something went wrong"
            Voice.listening -> "Listening"
            Voice.speaking -> "Speaking"
            Voice.muted -> "Muted"
            session != null -> "Session on"
            controls -> "Ready"
            else -> "Controls off"
        }
        statusSub?.text = when {
            GeminiLive.state == GeminiLive.State.ERROR -> GeminiLive.lastError
            geminiLive -> "Gemini Live is on. Just speak."
            session != null -> "Tap Start Gemini Live, or use the mic."
            controls -> "One tap, then speak."
            else -> "Turn on Smart Dive controls to begin."
        }
        timerView?.text = if (session != null && remaining > 0)
            Ui.mmss(remaining) + " left" else ""
        geminiButton?.apply {
            text = if (GeminiLive.active) "Stop Gemini Live"
            else "Start Gemini Live"
            background = if (GeminiLive.active) Ui.danger(this@MainActivity)
            else Ui.primary(this@MainActivity)
            setTextColor(if (GeminiLive.active) Ui.TEXT else Ui.ON_PRIMARY)
        }
        sessionButton?.text = if (session != null) "Stop session"
        else "Start session"
        micCard?.text = when {
            Voice.listening -> "Listening"
            Voice.speaking -> "Speaking"
            Voice.muted -> "Muted"
            else -> "Mic"
        }
        micCard?.setTextColor(if (Voice.muted) Ui.AMBER else Ui.TEXT)
        setToggle(muteCard, if (Voice.muted) "Muted" else "On",
            if (Voice.muted) Ui.RED else Ui.GREEN)
        setToggle(liveCard, if (ClaudeForeground.liveActive) "On" else "Off",
            if (ClaudeForeground.liveActive) Ui.GREEN else 0xff555560.toInt())
        setToggle(controlsCard, if (controls) "Enabled" else "Off",
            if (controls) Ui.GREEN else Ui.AMBER)
        val live = geminiLive || session != null
        if (live && !pillPulsing && !Motion.reducedMotion(this)) {
            pillPulsing = true
            connDot?.animate()?.scaleX(1.45f)?.scaleY(1.45f)?.alpha(0.55f)
                ?.setDuration(650)?.setInterpolator(Motion.easeInOut)
                ?.withEndAction {
                    connDot?.animate()?.scaleX(1f)?.scaleY(1f)?.alpha(1f)
                        ?.setDuration(650)?.setInterpolator(Motion.easeInOut)
                        ?.withEndAction { pillPulsing = false }?.start()
                }?.start()
        }
        val lines = mutableListOf<String>()
        if (GeminiLive.lastInput.isNotEmpty())
            lines.add("You: " + GeminiLive.lastInput)
        if (GeminiLive.lastOutput.isNotEmpty())
            lines.add("Gemini: " + GeminiLive.lastOutput)
        if (Voice.partial.isNotEmpty()) lines.add("… " + Voice.partial)
        if (Voice.lastTranscript.isNotEmpty() && !GeminiLive.active)
            lines.add("You: " + Voice.lastTranscript)
        if (Voice.lastReply.isNotEmpty() && !GeminiLive.active)
            lines.add("Smart Dive: " + Voice.lastReply)
        if (Voice.lastError.isNotEmpty() && !Voice.listening &&
            !GeminiLive.active)
            lines.add(Voice.lastError)
        val transcript = if (lines.isEmpty())
            "Tap Start Gemini Live, then speak."
        else lines.joinToString("\n")
        // Complex-task progress.
        val taskPhase = TaskEngine.phase
        taskStatusView?.text = when (taskPhase) {
            TaskEngine.Phase.IDLE -> ""
            TaskEngine.Phase.PLANNING -> "Planning…"
            TaskEngine.Phase.RUNNING ->
                "Step ${TaskEngine.stepIndex}/${TaskEngine.stepTotal}: " +
                    TaskEngine.currentStep
            TaskEngine.Phase.AWAITING_CONFIRM ->
                "Confirm: " + TaskEngine.confirmPrompt
            TaskEngine.Phase.DONE -> "Done"
            TaskEngine.Phase.FAILED -> TaskEngine.lastSummary
            TaskEngine.Phase.CANCELLED -> "Cancelled"
        }
        taskLogView?.text = TaskEngine.log().takeLast(6)
            .joinToString("\n") { "• " + it.text }
        taskConfirmRow?.visibility =
            if (taskPhase == TaskEngine.Phase.AWAITING_CONFIRM)
                View.VISIBLE else View.GONE
        taskStopBtn?.visibility =
            if (TaskEngine.isRunning()) View.VISIBLE else View.GONE
        if (transcript != lastTranscriptText) {
            val first = lastTranscriptText == null
            lastTranscriptText = transcript
            transcriptView?.text = transcript
            if (!first && Voice.partial.isEmpty() &&
                !Motion.reducedMotion(this)) {
                transcriptView?.alpha = 0.25f
                transcriptView?.translationY = Ui.dp(this, 8f).toFloat()
                transcriptView?.animate()?.alpha(1f)?.translationY(0f)
                    ?.setDuration(280)?.setInterpolator(Motion.easeOut)?.start()
            }
        }
    }
}

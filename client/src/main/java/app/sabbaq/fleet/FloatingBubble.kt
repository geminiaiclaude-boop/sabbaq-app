package app.sabbaq.fleet

import android.animation.ValueAnimator
import app.sabbaq.R
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.network.SupabaseClient
import app.sabbaq.service.FloatingControlService
import app.sabbaq.service.KeeperService
import app.sabbaq.ui.MainActivity
import kotlin.math.abs

/** Whether the floating control drawn in one language must be drawn again (null: not drawn). */
object BubbleLanguage {
    fun rebuild(builtArabic: Boolean?, nowArabic: Boolean): Boolean = builtArabic != null && builtArabic != nowArabic
}

/**
 * Where the floating control may rest on the screen's height: 100 dp from the top and 150 dp from the bottom, in
 * density-independent units. As raw pixels the margins shrank to a third on a dense screen, and the control could
 * sit under the status bar or over the ride app's accept button.
 */
object BubbleEdge {
    const val TOP_DP = 100f
    const val BOTTOM_DP = 150f

    fun yRange(screenHeightPx: Int, viewHeightPx: Int, density: Float): IntRange {
        val top = (TOP_DP * density).toInt()
        return top..(screenHeightPx - viewHeightPx - (BOTTOM_DP * density).toInt()).coerceAtLeast(top)
    }
}

/**
 * The reference engine's floating control (its overlay sidebar), rebuilt for Sabbaq:
 * - collapsed: a 56 dp ring with the app icon, a status dot (green running, red stopped) and an
 *   green glow that breathes while monitoring runs; dragged anywhere, it snaps to the nearest
 *   side edge (300 ms) and keeps 100 dp from the top and 150 dp from the bottom;
 * - tapped: a 220 dp glass card with the title, a drag handle, a collapse button, «المستخدم»
 *   (opens Sabbaq), the engine button («🚀 بدء» / «⏹️ إيقاف»)
 *   and «إغلاق», which hides the control.
 *
 * As in the reference it is independent of the engine: the driver shows it with «الزر العائم» on
 * the dashboard (which needs "display over other apps", the reference's only window type), it
 * stays while monitoring is stopped so the engine button can start it again, and only «إغلاق»
 * hides it until the dashboard button is pressed again. While it is shown and monitoring is off,
 * FloatingControlService keeps the process in the foreground, as the reference's service does.
 */
object FloatingBubble {
    // Created on first use: loading this object must not touch the main looper (unit tests, early starts).
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var host: Context? = null
    private var root: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var collapsed: View? = null
    private var card: View? = null
    private var glow: View? = null
    private var dot: View? = null
    private var engineEmoji: TextView? = null
    private var engineText: TextView? = null
    private var engineButton: View? = null
    private var breathing: ValueAnimator? = null

    fun permitted(context: Context): Boolean = AndroidSettings.canDrawOverlays(context)

    /**
     * Opens "display over other apps" on Sabbaq's own switch, as the reference does: the public
     * action with our package, sent from the activity with startActivityForResult. Android 11+ opens
     * the app's own page only when it knows the caller is that app, which a result request tells it;
     * the plain startActivity (new task) Sabbaq used showed the whole list (owner, 2026-10-31). Without
     * an activity (rare) the list opens with a «pick Sabbaq» hint.
     */
    fun openPermission(context: Context) {
        val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
            .firstOrNull { it is android.app.Activity } as? android.app.Activity
        val intent = app.sabbaq.ui.SettingsHighlight.forApp(context, Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
        if (activity != null && runCatching { activity.startActivityForResult(intent, REQUEST_OVERLAY) }.isSuccess) return
        val listed = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (listed && Build.VERSION.SDK_INT >= 30) {
            android.widget.Toast.makeText(context, context.getString(app.sabbaq.R.string.float_pick_sabbaq), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private const val REQUEST_OVERLAY = 1003

    /** Gives the control a context to draw from; the app and the accessibility service both call it. */
    fun attach(context: Context) {
        host = context.applicationContext
        main.post { refresh() }
    }

    /**
     * The dashboard's «الزر العائم» (the reference's toggleOverlay): shows the control, or returns
     * false when "display over other apps" is not allowed yet.
     */
    fun show(context: Context): Boolean {
        if (!permitted(context)) return false
        Settings.floatingBubble = true
        attach(context)
        return true
    }

    /** The dashboard switch turned off: the same as the control's own close button. */
    private val restoreTouch = Runnable { setTouchable(true) }

    /**
     * The engine is about to touch the screen: the floating button lets touches through for a moment, so a tap on an
     * accept button under it lands on the button. Must run on the main thread, before the gesture is sent.
     */
    fun letTouchesThrough(ms: Long = 600L) {
        if (Looper.myLooper() != Looper.getMainLooper() || root == null) return
        setTouchable(false)
        main.removeCallbacks(restoreTouch)
        main.postDelayed(restoreTouch, ms)
    }

    private fun setTouchable(touchable: Boolean) {
        val view = root ?: return
        val lp = params ?: return
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val next = if (touchable) lp.flags and flag.inv() else lp.flags or flag
        if (next == lp.flags) return
        lp.flags = next
        runCatching { (view.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).updateViewLayout(view, lp) }
    }

    fun hide() {
        Settings.floatingBubble = false
        refresh()
    }

    /** Shows, hides or updates the control for the current state; safe from any thread. */
    fun refresh() {
        // Nothing to show or hide until the service hosting the control is connected.
        if (host == null) return
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { refresh() }; return }
        val service = host ?: return
        val wanted = Settings.floatingBubble && permitted(service) && SupabaseClient.hasSavedSession()
        if (!wanted) { remove(); FloatingControlService.sync(service, false); return }
        // Its labels are drawn once, in the language of the moment: a language change rebuilds it.
        if (BubbleLanguage.rebuild(builtArabic, LocaleManager.isArabic())) remove()
        if (root == null) build(service)
        applyState()
        // Monitoring holds the process while it runs; otherwise the control's own service does.
        FloatingControlService.sync(service, root != null && !KeeperService.isRunning)
    }

    private fun dp(context: Context, v: Float): Int = (v * context.resources.displayMetrics.density).toInt()

    private fun shape(oval: Boolean, fill: Int, radiusDp: Float = 0f, strokeDp: Float = 0f, stroke: Int = 0, context: Context) =
        GradientDrawable().apply {
            shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
            setColor(fill)
            if (!oval) cornerRadius = dp(context, radiusDp).toFloat()
            if (strokeDp > 0f) setStroke(dp(context, strokeDp), stroke)
        }

    private fun label(context: Context, text: String, sp: Float, color: Int = Color.WHITE) = TextView(context).apply {
        this.text = text; textSize = sp; setTextColor(color); gravity = Gravity.CENTER
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun build(ctx: Context) {
        val ar = LocaleManager.isArabic()
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val frame = FrameLayout(ctx)

        // Collapsed: glow 72 dp, ring 56 dp with the app icon, status dot 14 dp.
        val collapsedView = FrameLayout(ctx)
        val glowView = View(ctx).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0x6022C55E, 0x301B8354, 0x001B8354)).apply {
                shape = GradientDrawable.OVAL; gradientType = GradientDrawable.RADIAL_GRADIENT; gradientRadius = dp(ctx, 36f).toFloat()
            }
        }
        collapsedView.addView(glowView, FrameLayout.LayoutParams(dp(ctx, 72f), dp(ctx, 72f)))
        // The brand's navy disc and the bare mark: the launcher icon is a square and showed as one inside the ring.
        val ring = FrameLayout(ctx).apply { background = shape(true, 0xFF1F2A37.toInt(), strokeDp = 2.5f, stroke = 0xFF22C55E.toInt(), context = ctx) }
        val icon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_bubble_mark)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        ring.addView(icon, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        collapsedView.addView(ring, FrameLayout.LayoutParams(dp(ctx, 56f), dp(ctx, 56f), Gravity.CENTER))
        val statusDot = View(ctx)
        collapsedView.addView(statusDot, FrameLayout.LayoutParams(dp(ctx, 14f), dp(ctx, 14f), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(ctx, 8f); marginEnd = dp(ctx, 8f)
        })
        collapsedView.contentDescription = if (ar) "تحكم سبّاق" else "Sabbaq control"

        // Expanded glass card, 220 dp.
        val cardView = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(false, 0xDD1A1A2E.toInt(), radiusDp = 30f, strokeDp = 1.5f, stroke = 0x4DFFFFFF, context = ctx)
            val pad = dp(ctx, 14f); setPadding(pad, pad, pad, pad)
            visibility = View.GONE
        }
        val header = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val drag = ImageView(ctx).apply { setImageResource(android.R.drawable.ic_menu_sort_by_size); alpha = 0.7f }
        header.addView(drag, LinearLayout.LayoutParams(dp(ctx, 32f), dp(ctx, 32f)))
        header.addView(label(ctx, if (ar) "تحكم سبّاق" else "Sabbaq Control", 14f, 0xCCFFFFFF.toInt()),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val collapse = label(ctx, if (ar) "‹" else "›", 18f, 0xFFFFD700.toInt()).apply {
            background = shape(true, 0x66FFD700, strokeDp = 2f, stroke = 0xFFFFD700.toInt(), context = ctx)
        }
        header.addView(collapse, LinearLayout.LayoutParams(dp(ctx, 30f), dp(ctx, 30f)))
        cardView.addView(header)

        val launch = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun launchButton(emoji: String, text: String, fill: Int, stroke: Int) = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = shape(false, fill, radiusDp = 16f, strokeDp = 1f, stroke = stroke, context = ctx)
            addView(label(ctx, emoji, 16f)); addView(label(ctx, " $text", 12f))
        }
        // The administration has its own app (owner, 2026-11-23): the drivers' control opens the drivers' app only.
        val user = launchButton("📱", if (ar) "المستخدم" else "User", 0xCC065F46.toInt(), 0x8034D399.toInt())
        launch.addView(user, LinearLayout.LayoutParams(0, dp(ctx, 48f), 1f))
        cardView.addView(launch, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(ctx, 10f) })

        val engine = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val emoji = label(ctx, "🚀", 20f)
        val engineLabel = label(ctx, "", 18f)
        engine.addView(emoji); engine.addView(engineLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(ctx, 8f) })
        cardView.addView(engine, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 54f)).apply { topMargin = dp(ctx, 10f) })

        val close = label(ctx, if (ar) "إغلاق" else "Close", 13f, 0xFFFFB3B3.toInt()).apply {
            background = shape(false, 0x22FFFFFF, radiusDp = 12f, context = ctx)
        }
        cardView.addView(close, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 40f)).apply { topMargin = dp(ctx, 10f) })

        frame.addView(collapsedView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        frame.addView(cardView, FrameLayout.LayoutParams(dp(ctx, 220f), FrameLayout.LayoutParams.WRAP_CONTENT))

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = Settings.floatingBubbleX; y = Settings.floatingBubbleY }

        fun haptic(v: View) = v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        fun expand(expanded: Boolean) {
            collapsedView.visibility = if (expanded) View.GONE else View.VISIBLE
            cardView.visibility = if (expanded) View.VISIBLE else View.GONE
            runCatching { wm.updateViewLayout(frame, lp) }
            if (!expanded) main.post { snapToEdge(wm, frame, lp) }
        }

        // Dragging (collapsed control or the card's handle) with a tap on the collapsed control expanding it.
        fun dragger(tapAction: (() -> Unit)?) = object : View.OnTouchListener {
            var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { snapAnimator?.cancel(); downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - downX).toInt(); val dy = (e.rawY - downY).toInt()
                        if (!moved && (abs(dx) > dp(ctx, 8f) || abs(dy) > dp(ctx, 8f))) moved = true
                        if (moved) { lp.x = startX + dx; lp.y = startY + dy; runCatching { wm.updateViewLayout(frame, lp) } }
                    }
                    MotionEvent.ACTION_UP -> if (moved) snapToEdge(wm, frame, lp) else tapAction?.invoke()
                    // A drag cut by a call or a system window still settles at the edge (audit A4-21).
                    MotionEvent.ACTION_CANCEL -> if (moved) snapToEdge(wm, frame, lp)
                }
                return true
            }
        }
        collapsedView.setOnTouchListener(dragger { haptic(collapsedView); expand(true) })
        drag.setOnTouchListener(dragger(null))
        collapse.setOnClickListener { haptic(it); expand(false) }
        user.setOnClickListener { haptic(it); openApp(ctx); expand(false) }
        engine.setOnClickListener { haptic(it); toggleEngine(ctx) }
        // refresh, not remove: it also stops the control's service and its «ظاهر» notification.
        close.setOnClickListener { haptic(it); Settings.floatingBubble = false; refresh() }

        if (runCatching { wm.addView(frame, lp) }.isFailure) return
        root = frame; params = lp; collapsed = collapsedView; card = cardView; glow = glowView; dot = statusDot
        builtArabic = ar
        engineEmoji = emoji; engineText = engineLabel; engineButton = engine
        main.post { snapToEdge(wm, frame, lp) }
    }

    /** Running: green dot, breathing glow, red «⏹️ إيقاف»; stopped: red dot, no glow, green «🚀 بدء». */
    private fun applyState() {
        val ctx: Context = host ?: return
        val ar = LocaleManager.isArabic()
        val running = Settings.isActive && Settings.monitoringWanted
        dot?.background = shape(true, if (running) 0xFF4CAF50.toInt() else 0xFFE53935.toInt(), strokeDp = 2f, stroke = Color.WHITE, context = ctx)
        engineEmoji?.text = if (running) "⏹️" else "🚀"
        engineText?.text = if (running) (if (ar) "إيقاف" else "STOP") else (if (ar) "بدء" else "START")
        engineButton?.background = shape(false, if (running) 0xFFEF4444.toInt() else 0xFF10B981.toInt(), radiusDp = 25f,
            strokeDp = 1.5f, stroke = 0xB3FFFFFF.toInt(), context = ctx)
        glow?.visibility = if (running) View.VISIBLE else View.GONE
        if (running) startBreathing() else stopBreathing()
    }

    private fun startBreathing() {
        if (breathing?.isRunning == true) return
        val g = glow ?: return
        breathing = ValueAnimator.ofFloat(1f, 1.3f).apply {
            duration = 1_000L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { val s = it.animatedValue as Float; g.scaleX = s; g.scaleY = s; g.alpha = 1.6f - s }
            start()
        }
    }

    private fun stopBreathing() {
        breathing?.cancel(); breathing = null
        glow?.apply { scaleX = 1f; scaleY = 1f; alpha = 1f }
    }

    /** The reference's snapToEdge: nearest side in 300 ms, within [BubbleEdge]'s margins. */
    private fun snapToEdge(wm: WindowManager, view: View, lp: WindowManager.LayoutParams, tries: Int = 0) {
        // Not measured yet: asked again after the next frame, a few times (audit 03 M-07: with a width of 0 the target was
        // the screen's right edge itself, the control went off screen and that place was saved).
        if (view.width <= 0) {
            if (tries < 5) view.post { snapToEdge(wm, view, lp, tries + 1) }
            return
        }
        val metrics = view.resources.displayMetrics
        val target = if (lp.x + view.width / 2 < metrics.widthPixels / 2) 0 else metrics.widthPixels - view.width
        val rangeY = BubbleEdge.yRange(metrics.heightPixels, view.height, metrics.density)
        // One snap at a time, ended with the control (audit A4-21: a second drag or a close met the first still running).
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(lp.x, target).apply {
            duration = 300L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                lp.x = it.animatedValue as Int
                lp.y = lp.y.coerceIn(rangeY)
                runCatching { wm.updateViewLayout(view, lp) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (root != null) { Settings.floatingBubbleX = lp.x; Settings.floatingBubbleY = lp.y }
                    if (snapAnimator === animation) snapAnimator = null
                }
            })
            start()
        }
    }

    private fun openRoute(ctx: Context, route: String) {
        runCatching {
            ctx.startActivity(Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_ROUTE, route))
        }.onFailure { openApp(ctx) }
    }

    private fun openApp(ctx: Context) {
        runCatching {
            ctx.startActivity(Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_ROUTE, "driver"))
        }
    }

    /**
     * The reference's engine button: stop = monitoring off now («⏸️ تم إيقاف العمل»); start =
     * monitoring on when consent and a confirmed subscription are on the device, otherwise the app
     * opens to finish what is missing.
     */
    private fun toggleEngine(ctx: Context) {
        val ar = LocaleManager.isArabic()
        if (Settings.isActive && Settings.monitoringWanted) {
            Settings.stopMonitoring("bubble_stop")
            Settings.isActive = false
            runCatching { ctx.stopService(Intent(ctx, KeeperService::class.java)) }
            Toast.makeText(ctx, if (ar) "⏸️ تم إيقاف العمل" else "⏸️ Everything paused", Toast.LENGTH_SHORT).show()
            applyState()
            return
        }
        // One rule for every start (audit A4-02): the gate's, so a clock set back or a forced update starts nothing.
        val canStart = app.sabbaq.service.EngineGate.startRefusal(ctx) == null
        if (!canStart) {
            // The driver asked to run: kept so Sabbaq starts by itself once what is missing is done (PendingStart).
            Settings.startPendingAtMs = System.currentTimeMillis()
            openApp(ctx); return
        }
        if (!app.sabbaq.telemetry.DeviceHealthProbe.accessibilityEnabled(ctx)) {
            // Monitoring without the accessibility service reads no offer (2026-11-13: two drivers «on» with it off):
            // its setting opens, and Sabbaq starts by itself once it is on (PendingStart).
            Settings.startPendingAtMs = System.currentTimeMillis()
            runCatching { app.sabbaq.telemetry.TelemetryRepository.trace(app.sabbaq.core.TelemetryStage.PAUSED, "bubble_start_needs_a11y") }
            Toast.makeText(ctx, if (ar) "فعّل خدمة الوصول لسبّاق، وسيبدأ العمل وحده بعدها" else "Turn on Sabbaq's accessibility service; it starts by itself then",
                Toast.LENGTH_LONG).show()
            // A sideloaded phone on Android 13+ locks the switch: the app opens on the guide that unlocks it.
            if (app.sabbaq.ui.AccessibilitySetup.requiresRestrictedSettingsGuidance(ctx)) openRoute(ctx, app.sabbaq.ui.MainActivity.ROUTE_A11Y_GUIDE)
            else runCatching {
                ctx.startActivity(app.sabbaq.ui.AccessibilitySetup.accessibilitySettingsIntent(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { openApp(ctx) }
            applyState()
            return
        }
        Settings.monitoringWanted = true
        Settings.isActive = true
        val why = KeeperService.resumeOrWhy(ctx)
        if (why != null) {
            Settings.isActive = false
            Settings.stopMonitoring("bubble_fail.$why")
            val say = when (why) {
                "no_session" -> if (ar) "سجّل الدخول في سبّاق لبدء العمل" else "Sign in to Sabbaq to start"
                else -> if (ar) "افتح سبّاق لبدء العمل" else "Open Sabbaq to start"
            }
            Toast.makeText(ctx, say, Toast.LENGTH_LONG).show()
            openApp(ctx)
        }
        applyState()
    }

    private var snapAnimator: ValueAnimator? = null

    private fun remove() {
        snapAnimator?.cancel()
        snapAnimator = null
        stopBreathing()
        val view = root ?: return
        val wm = host?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        runCatching { wm?.removeView(view) }
        root = null; params = null; collapsed = null; card = null; glow = null; dot = null
        engineEmoji = null; engineText = null; engineButton = null
        builtArabic = null
    }

    /** The language the control's labels were drawn in; null while it is not shown. */
    private var builtArabic: Boolean? = null

    const val EXTRA_ROUTE = "app.sabbaq.extra.ROUTE"
}

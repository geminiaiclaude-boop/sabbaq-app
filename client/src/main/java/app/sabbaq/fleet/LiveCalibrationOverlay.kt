package app.sabbaq.fleet

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Turbo's point calibrated on the ride app itself (audit 31-03): the ride app opens and a crosshair floats over it; the
 * driver drags it onto the accept button of an offer (or where the button appears) and saves. The point is kept for that
 * app only, in screen pixels, the space the engine's touches use. Calibration only sets where turbo aims: every
 * coordinate touch still passes TouchAim, which sends it only when the accept button is under it (owner, 2026-11-30:
 * accept on the button only, no blind emergency tap).
 */
object LiveCalibrationOverlay {
    private val main = Handler(Looper.getMainLooper())
    private var cross: View? = null
    private var bar: View? = null

    fun showing(): Boolean = cross != null

    /** Opens [app] and shows the crosshair over it. False when Sabbaq may not draw over other apps. */
    fun start(context: Context, app: RideApp): Boolean {
        val ctx = context.applicationContext
        if (!FloatingBubble.permitted(ctx)) return false
        dismiss(ctx)
        RideApps.packages(app.toTarget(), ctx.packageName).firstOrNull { it != ctx.packageName }
            ?.let { ctx.packageManager.getLaunchIntentForPackage(it) }
            ?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            ?.let { runCatching { ctx.startActivity(it) } }
        main.post { show(ctx, app) }
        return true
    }

    fun dismiss(context: Context) {
        val wm = context.applicationContext.getSystemService(WindowManager::class.java) ?: return
        cross?.let { runCatching { wm.removeView(it) } }
        bar?.let { runCatching { wm.removeView(it) } }
        cross = null
        bar = null
    }

    private fun RideApp.toTarget() = when (this) {
        RideApp.JEENY -> app.sabbaq.core.engine.TargetApp.JEENY
        RideApp.BOLT -> app.sabbaq.core.engine.TargetApp.BOLT
        RideApp.PETRA -> app.sabbaq.core.engine.TargetApp.PETRA
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun show(ctx: Context, app: RideApp) {
        val wm = ctx.getSystemService(WindowManager::class.java) ?: return
        val density = ctx.resources.displayMetrics.density
        val size = (72 * density).toInt()
        val half = size / 2
        val metrics = ctx.resources.displayMetrics
        val saved = Settings.engineConfig.turboPoint(app.name.lowercase())
        val crossLp = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (saved?.first ?: metrics.widthPixels / 2) - half
            y = (saved?.second ?: (metrics.heightPixels * 0.85).toInt()) - half
        }
        val crosshair = Crosshair(ctx, density)
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        crosshair.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = crossLp.x; startY = crossLp.y }
                MotionEvent.ACTION_MOVE -> {
                    crossLp.x = (startX + (e.rawX - downX)).toInt().coerceIn(-half, metrics.widthPixels - half)
                    crossLp.y = (startY + (e.rawY - downY)).toInt().coerceIn(-half, metrics.heightPixels - half)
                    runCatching { wm.updateViewLayout(crosshair, crossLp) }
                }
            }
            true
        }
        val ar = LocaleManager.isArabic()
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (12 * density).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply { setColor(Color.parseColor("#1F2A37")); cornerRadius = 16 * density }
            addView(TextView(ctx).apply {
                setTextColor(Color.WHITE)
                textSize = 14f
                text = if (ar) "اسحب الدائرة إلى زر القبول في ${appName(app, true)} ثم احفظ. لا يُنقر إلا وزر القبول تحتها."
                else "Drag the circle onto ${appName(app, false)}'s accept button, then save. Nothing is tapped unless the accept button is under it."
            })
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
            row.addView(button(ctx, density, if (ar) "إلغاء" else "Cancel", Color.parseColor("#F4F4F4"), Color.parseColor("#1F2A37")) { dismiss(ctx) })
            row.addView(button(ctx, density, if (ar) "حفظ" else "Save", Color.parseColor("#1B8354"), Color.WHITE) {
                val px = crossLp.x + half
                val py = crossLp.y + half
                save(ctx, app, px, py)
            })
            addView(row)
        }
        val barLp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP
            y = (48 * density).toInt()
        }
        runCatching { wm.addView(panel, barLp); bar = panel }
        runCatching { wm.addView(crosshair, crossLp); cross = crosshair }
    }

    private fun save(ctx: Context, app: RideApp, x: Int, y: Int) {
        dismiss(ctx)
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            val cfg = Settings.engineConfig
            val ok = Settings.saveEngineConfig(cfg.copy(turboPoints = cfg.turboPoints + (app.name.lowercase() to listOf(x, y))))
            val ar = LocaleManager.isArabic()
            Toast.makeText(ctx, if (ok) (if (ar) "حُفظت نقطة ${appName(app, true)}" else "${appName(app, false)} point saved")
                else (if (ar) "تعذر الحفظ، حاول مرة أخرى" else "Could not save, try again"), Toast.LENGTH_SHORT).show()
        }
    }

    internal fun appName(app: RideApp, ar: Boolean) = when (app) {
        RideApp.JEENY -> if (ar) "جيني" else "Jeeny"
        RideApp.BOLT -> if (ar) "بولت" else "Bolt"
        RideApp.PETRA -> if (ar) "بترا" else "Petra"
    }

    private fun button(ctx: Context, density: Float, label: String, bg: Int, fg: Int, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        setTextColor(fg)
        textSize = 15f
        gravity = Gravity.CENTER
        minHeight = (48 * density).toInt()
        minWidth = (96 * density).toInt()
        val pad = (12 * density).toInt()
        setPadding(pad, 0, pad, 0)
        background = GradientDrawable().apply { setColor(bg); cornerRadius = 16 * density }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = (8 * density).toInt(); topMargin = (8 * density).toInt() }
        setOnClickListener { onClick() }
    }

    /** A ring with a centre dot: the centre is the point saved. */
    private class Crosshair(ctx: Context, private val density: Float) : View(ctx) {
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * density; color = Color.parseColor("#1B8354") }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(60, 27, 131, 84) }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#D92D20") }
        override fun onDraw(canvas: Canvas) {
            val c = width / 2f
            canvas.drawCircle(c, c, c - 3 * density, fill)
            canvas.drawCircle(c, c, c - 3 * density, ring)
            canvas.drawLine(c, 6 * density, c, width - 6 * density, ring)
            canvas.drawLine(6 * density, c, width - 6 * density, c, ring)
            canvas.drawCircle(c, c, 4 * density, dot)
        }
    }
}

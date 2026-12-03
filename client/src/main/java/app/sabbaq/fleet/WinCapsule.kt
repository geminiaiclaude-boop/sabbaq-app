package app.sabbaq.fleet

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/**
 * The win capsule (audit 33-14, Gemini 279 #274): a confirmed accept said for three seconds at the top of the screen,
 * over the ride app, without taking a touch or the focus (FLAG_NOT_TOUCHABLE, FLAG_NOT_FOCUSABLE), so the next tap goes
 * to the ride app as if it were not there. An accept taken with the screen locked is kept and shown the moment the phone
 * is unlocked (ACTION_USER_PRESENT). Only with the «display over other apps» permission the floating control uses.
 */
object WinCapsule {
    const val SHOW_MS = 3_000L
    private const val PREFS = "sabbaq_win_capsule"
    private const val KEY_PENDING = "pending"
    private const val KEY_PENDING_AT = "pending_at"
    /** A locked accept older than this is not shown at the unlock: it is no news any more. */
    private const val PENDING_MAX_MS = 12 * 60 * 60_000L
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var shown: View? = null

    /** The line for an accept: the fare in its currency and the tap's time, each when known. */
    fun line(fare: Double?, provider: String?, tapMs: Long?, ar: Boolean): String {
        val parts = ArrayList<String>()
        parts += if (ar) "✓ قُبل" else "✓ Accepted"
        fare?.takeIf { it > 0.0 && it.isFinite() }?.let { f ->
            val c = app.sabbaq.notifications.FareText.currencyOf(provider)
            val n = if (f % 1.0 == 0.0) f.toLong().toString() else app.sabbaq.core.Platform.fixed(f, 2)
            parts += n + " " + (if (ar) c.arShort else c.enShort)
        }
        tapMs?.takeIf { it in 1..60_000 }?.let { parts += if (ar) "$it م.ث" else "$it ms" }
        return parts.joinToString(" · ")
    }

    /** A confirmed accept: on the screen now, or kept for the unlock when the screen was locked or off. */
    fun onWin(context: Context, fare: Double?, provider: String?, tapMs: Long?, locked: Boolean) {
        val ctx = context.applicationContext
        val ar = app.sabbaq.LocaleManager.isArabic()
        val text = line(fare, provider, tapMs, ar)
        if (locked) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_PENDING, (if (ar) "والشاشة مقفلة: " else "With the screen locked: ") + text)
                .putLong(KEY_PENDING_AT, System.currentTimeMillis()).apply()
        } else show(ctx, text)
    }

    /** The phone was unlocked: the accept taken while it was locked, once. */
    fun showPending(context: Context) {
        val ctx = context.applicationContext
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val text = p.getString(KEY_PENDING, null) ?: return
        val at = p.getLong(KEY_PENDING_AT, 0L)
        p.edit().remove(KEY_PENDING).remove(KEY_PENDING_AT).apply()
        if (System.currentTimeMillis() - at in 0..PENDING_MAX_MS) show(ctx, text)
    }

    private fun show(context: Context, text: String) {
        if (!android.provider.Settings.canDrawOverlays(context)) return
        main.post {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            shown?.let { old -> runCatching { wm.removeView(old) } }
            val density = context.resources.displayMetrics.density
            val view = TextView(context).apply {
                this.text = text
                textSize = 15f
                setTextColor(Color.WHITE)
                val pad = (12 * density).toInt()
                setPadding(pad * 2, pad, pad * 2, pad)
                background = GradientDrawable().apply { setColor(0xF01B8354.toInt()); cornerRadius = 24 * density }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (48 * density).toInt() }
            if (runCatching { wm.addView(view, lp) }.isFailure) return@post
            shown = view
            main.postDelayed({
                if (shown === view) shown = null
                runCatching { wm.removeView(view) }
            }, SHOW_MS)
        }
    }
}

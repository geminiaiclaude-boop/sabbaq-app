package app.sabbaq.stats

import android.content.Context

/**
 * The one place a confirmed accept is recorded with its facts (audits 33-11, 33-14): the window path and the
 * notification path both call it, so the day's numbers, the goal and the win line never disagree. Device-only.
 */
object WinLedger {
    private const val PREFS = "sabbaq_goal"
    private const val KEY_GOAL = "goal"
    private const val KEY_DATE = "work_date"
    private const val KEY_EARNED = "earned"

    fun confirmed(context: Context, fare: Double?, tapMs: Long?) {
        val app = context.applicationContext
        val power = app.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val keyguard = app.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        val locked = power?.isInteractive == false || keyguard?.isKeyguardLocked == true
        runCatching { OfferStatsStore.recordWin(fare, locked, tapMs) }
        runCatching { addEarned(app, fare) }
    }

    private fun workDate(): String {
        val now = java.time.LocalDateTime.now()
        return app.sabbaq.core.ShiftGoal.workDate(now.toLocalDate(), now.hour).toString()
    }

    @Synchronized private fun addEarned(context: Context, fare: Double?) {
        val f = fare?.takeIf { it.isFinite() && it > 0.0 && it < 100_000.0 } ?: return
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val date = workDate()
        val before = if (p.getString(KEY_DATE, null) == date) p.getFloat(KEY_EARNED, 0f).toDouble() else 0.0
        p.edit().putString(KEY_DATE, date).putFloat(KEY_EARNED, (before + f).toFloat()).apply()
    }

    fun earned(context: Context): Double {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (p.getString(KEY_DATE, null) == workDate()) p.getFloat(KEY_EARNED, 0f).toDouble() else 0.0
    }

    fun goal(context: Context): Double = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY_GOAL, 0f).toDouble()

    fun setGoal(context: Context, goal: Double) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat(KEY_GOAL, goal.coerceIn(0.0, 100_000.0).toFloat()).apply()
    }

    /** Another account on the phone, or the account deleted: the goal and the day's earnings go with the history. */
    fun clear(context: Context): Boolean =
        runCatching { context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit() }.getOrDefault(false)
}

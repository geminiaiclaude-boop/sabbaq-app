package app.sabbaq.stats

import android.content.Context
import app.sabbaq.notifications.FareText.Currency
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The one place a confirmed accept is recorded with its facts (audits 33-11, 33-14): the window path and the
 * notification path both call it, so the day's numbers, the goal and the win line never disagree. Device-only.
 * The day's fares are kept by currency (Gemini 279 #271: a riyal and a dinar fare were added into one number), the goal
 * in the currency it was set in; the day is a [StateFlow] the card follows live.
 */
object WinLedger {
    private const val PREFS = "sabbaq_goal"
    private const val KEY_GOAL = "goal"
    private const val KEY_GOAL_CURRENCY = "goal_currency"
    private const val KEY_DATE = "work_date"
    /** The riyal fares, the only sum kept before Gemini 279 #271. */
    private const val KEY_EARNED = "earned"
    private const val KEY_EARNED_JOD = "earned_jod"
    private const val KEY_FIRST_AT = "first_at"
    /** «<currency>:<fare>» of the day's last win: what «take back» removes, once. */
    private const val KEY_LAST = "last_win"
    private const val KEY_SAID = "milestones_said"
    private const val KEY_STOP_AT_GOAL = "stop_at_goal"
    private const val KEY_SHARE_SUGGESTED = "share_suggested_on"
    private const val KEY_SHARE_CODE = "share_with_code"

    data class Day(
        val earned: Map<Currency, Double>,
        val goal: Double,
        val goalCurrency: Currency,
        val firstAtMs: Long,
        val last: Pair<Currency, Double>?,
        val stopAtGoal: Boolean,
    ) {
        /** The day's fares in the goal's currency. */
        val goalEarned: Double get() = earned[goalCurrency] ?: 0.0
    }

    private val state = MutableStateFlow<Day?>(null)
    val day: StateFlow<Day?> = state.asStateFlow()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun workDate(): String {
        val now = java.time.LocalDateTime.now()
        return app.sabbaq.core.ShiftGoal.workDate(now.toLocalDate(), now.hour).toString()
    }

    private fun keyOf(c: Currency) = if (c == Currency.JOD) KEY_EARNED_JOD else KEY_EARNED

    /** The day as stored now, published to [day]. */
    @Synchronized fun refresh(context: Context): Day {
        val p = prefs(context)
        val today = p.getString(KEY_DATE, null) == workDate()
        val earned = if (!today) emptyMap() else Currency.values().associateWith { p.getFloat(keyOf(it), 0f).toDouble() }.filterValues { it > 0.0 }
        val last = p.getString(KEY_LAST, null)?.takeIf { today }?.split(':')?.takeIf { it.size == 2 }?.let { (c, f) ->
            runCatching { Currency.valueOf(c) }.getOrNull()?.let { cur -> f.toDoubleOrNull()?.let { cur to it } }
        }
        val d = Day(earned, p.getFloat(KEY_GOAL, 0f).toDouble(),
            runCatching { Currency.valueOf(p.getString(KEY_GOAL_CURRENCY, null) ?: "") }.getOrDefault(Currency.SAR),
            if (today) p.getLong(KEY_FIRST_AT, 0L) else 0L, last, p.getBoolean(KEY_STOP_AT_GOAL, false))
        state.value = d
        return d
    }

    fun confirmed(context: Context, fare: Double?, tapMs: Long?, provider: String? = null) {
        // Not «app»: that name would hide the app.sabbaq package in the paths below.
        val appContext = context.applicationContext
        val power = appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val keyguard = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        val locked = power?.isInteractive == false || keyguard?.isKeyguardLocked == true
        runCatching { OfferStatsStore.recordWin(fare, locked, tapMs) }
        // The win said on the screen now, or at the unlock when the screen was locked (Gemini 279 #274).
        runCatching { app.sabbaq.fleet.WinCapsule.onWin(appContext, fare, provider, tapMs, locked) }
        runCatching { addEarned(appContext, fare, app.sabbaq.notifications.FareText.currencyOf(provider)) }
    }

    @Synchronized private fun addEarned(context: Context, fare: Double?, currency: Currency) {
        val f = fare?.takeIf { it.isFinite() && it > 0.0 && it < 100_000.0 } ?: return
        val p = prefs(context)
        val date = workDate()
        val same = p.getString(KEY_DATE, null) == date
        val key = keyOf(currency)
        val before = if (same) p.getFloat(key, 0f).toDouble() else 0.0
        val now = System.currentTimeMillis()
        val edit = p.edit().putString(KEY_DATE, date)
        if (!same) edit.putFloat(KEY_EARNED, 0f).putFloat(KEY_EARNED_JOD, 0f).putLong(KEY_FIRST_AT, now).putString(KEY_SAID, "")
        else if (p.getLong(KEY_FIRST_AT, 0L) == 0L) edit.putLong(KEY_FIRST_AT, now)
        edit.putFloat(key, (before + f).toFloat()).putString(KEY_LAST, "${currency.name}:$f").apply()
        val d = refresh(context)
        if (currency != d.goalCurrency) return
        // 50, 80 and 100 % of the goal said once a day; at 100 % monitoring stops when the driver asked for it.
        val said = (if (same) p.getString(KEY_SAID, "").orEmpty() else "").split(',').mapNotNull { it.toIntOrNull() }.toSet()
        val crossed = app.sabbaq.core.DailyEarnings.crossed(before, before + f, d.goal, said)
        if (crossed.isEmpty()) return
        p.edit().putString(KEY_SAID, (said + crossed).joinToString(",")).apply()
        val top = crossed.max()
        val ar = app.sabbaq.LocaleManager.isArabic()
        val line = if (top >= 100) (if (ar) "بلغت هدف اليوم" else "You reached today's goal")
            else (if (ar) "بلغت $top بالمئة من هدف اليوم" else "$top percent of today's goal")
        runCatching { app.sabbaq.voice.VoiceAnnouncer.announce(app.sabbaq.voice.VoiceKind.Status, line) }
        if (top >= 100 && d.stopAtGoal) runCatching { app.sabbaq.Settings.stopMonitoring("goal_reached") }
    }

    /** Takes back the day's last win (the rider cancelled it): its fare leaves the day's sum, once. */
    @Synchronized fun undoLast(context: Context): Boolean {
        val p = prefs(context)
        val d = refresh(context)
        val (currency, fare) = d.last ?: return false
        val key = keyOf(currency)
        p.edit().putFloat(key, (p.getFloat(key, 0f) - fare.toFloat()).coerceAtLeast(0f)).remove(KEY_LAST).apply()
        refresh(context)
        return true
    }

    fun setGoal(context: Context, goal: Double, currency: Currency) {
        prefs(context).edit().putFloat(KEY_GOAL, goal.coerceIn(0.0, 100_000.0).toFloat()).putString(KEY_GOAL_CURRENCY, currency.name).apply()
        refresh(context)
    }

    /** The work day whose «share your day» suggestion was shown or answered (Gemini 279 #275). */
    fun shareSuggestedOn(context: Context): String? = prefs(context).getString(KEY_SHARE_SUGGESTED, null)

    fun markShareSuggested(context: Context) { prefs(context).edit().putString(KEY_SHARE_SUGGESTED, today()).apply() }

    /** The work day as the ledger counts it. */
    fun today(): String = workDate()

    /** The driver's choice to put their invite code on the day's image. */
    fun shareWithCode(context: Context): Boolean = prefs(context).getBoolean(KEY_SHARE_CODE, false)

    fun setShareWithCode(context: Context, on: Boolean) { prefs(context).edit().putBoolean(KEY_SHARE_CODE, on).apply() }

    fun setStopAtGoal(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_STOP_AT_GOAL, on).apply()
        refresh(context)
    }

    /** Another account on the phone, or the account deleted: the goal and the day's earnings go with the history. */
    fun clear(context: Context): Boolean =
        runCatching { prefs(context).edit().clear().commit() }.getOrDefault(false).also { if (it) state.value = null }
}

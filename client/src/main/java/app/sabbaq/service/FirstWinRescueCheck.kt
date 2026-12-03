package app.sabbaq.service

import android.content.Context
import app.sabbaq.core.FirstWinRescue

/**
 * «لماذا لم يأتِك قبول بعد؟» (audit 33-16) read from the phone, for the card under the start circle and for the
 * notification when the app is not open (Gemini 279 #276), with the driver's dismissal kept six hours.
 */
object FirstWinRescueCheck {
    /** Its own id (NotificationIdsTest). */
    const val FIRST_WIN_RESCUE_NOTIFICATION_ID = 1095
    private const val PREFS = "sabbaq_first_win"
    private const val KEY_DISMISSED_AT = "dismissed_at"
    private const val KEY_NOTIFIED_DAY = "notified_day"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The cause the phone shows now, or null (none, or the driver dismissed the card less than six hours ago). */
    fun cause(context: Context, nowMs: Long = System.currentTimeMillis()): FirstWinRescue.Cause? {
        if (FirstWinRescue.cooling(prefs(context).getLong(KEY_DISMISSED_AT, 0L), nowMs)) return null
        val started = app.sabbaq.Settings.lastMonitoringStartedAtMs
        val today = app.sabbaq.stats.OfferStatsStore.today()
        val unconfirmed = runCatching {
            val since = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            app.sabbaq.stats.OfferDecisionLogStore.snapshot().count {
                it.timestampEpochMs >= since && it.outcome == app.sabbaq.stats.DecisionLogOutcome.CONFIRMATION_TIMEOUT
            }
        }.getOrDefault(0)
        val presence = runCatching { app.sabbaq.ui.SupportedPlatforms.presence(context) }.getOrDefault(emptyMap())
        val target = app.sabbaq.Settings.engineConfig.targetApp
        return FirstWinRescue.cause(FirstWinRescue.Inputs(
            monitoringMs = if (started > 0) nowMs - started else 0L,
            acceptedToday = today?.acceptedOffers ?: 0L, seenToday = today?.visibleOffers ?: 0L,
            matchedToday = today?.matchedOffers ?: 0L, rejectedToday = today?.rejectedOffers ?: 0L,
            unconfirmedToday = unconfirmed,
            rideAppInstalled = presence.values.any { it == app.sabbaq.ui.SupportedPlatforms.Presence.READABLE },
            otherTappers = CoexistenceAdvisor.contending(context),
            notificationAccessMissing = NotificationAccess.needed(target) && !NotificationAccess.isGranted(context),
        ))
    }

    /** The driver closed the card: it stays away six hours, the notification with it. */
    fun dismiss(context: Context) {
        prefs(context).edit().putLong(KEY_DISMISSED_AT, System.currentTimeMillis()).apply()
        runCatching { context.getSystemService(android.app.NotificationManager::class.java)?.cancel(FIRST_WIN_RESCUE_NOTIFICATION_ID) }
    }

    /**
     * From the monitoring service's minute loop: the cause said once a day as a notification while Sabbaq is not on the
     * screen (the card says it when it is). It opens Sabbaq where the card is.
     */
    fun notifyIfDue(service: KeeperService) {
        if (app.sabbaq.ui.MainActivity.visible) return
        val p = prefs(service)
        val day = java.time.LocalDate.now().toString()
        if (p.getString(KEY_NOTIFIED_DAY, null) == day) return
        val cause = cause(service) ?: return
        p.edit().putString(KEY_NOTIFIED_DAY, day).apply()
        val ar = app.sabbaq.LocaleManager.isArabic()
        val text = service.getString(when (cause) {
            FirstWinRescue.Cause.NO_RIDE_APP -> app.sabbaq.R.string.rescue_no_app
            FirstWinRescue.Cause.OTHER_TAPPER -> app.sabbaq.R.string.rescue_other_tapper
            FirstWinRescue.Cause.CONDITIONS_TOO_STRICT -> app.sabbaq.R.string.rescue_strict
            FirstWinRescue.Cause.TAPS_UNCONFIRMED -> app.sabbaq.R.string.rescue_unconfirmed
            FirstWinRescue.Cause.NOTIFICATION_ACCESS -> app.sabbaq.R.string.rescue_notif
        })
        service.notifyAlert(FIRST_WIN_RESCUE_NOTIFICATION_ID, if (ar) "لم يأتِك قبول بعد؟" else "No accept yet?", text)
    }
}

package app.sabbaq.stats

import android.content.Context

/**
 * The account the device-only history belongs to: the decision log (fares and limits read), «أرقامك» and their
 * totals. They carry no account themselves, so a second account signing in on the same phone inherited the first
 * one's history. The owner is stamped with [app.sabbaq.network.SupabaseClient.accountKey] (a hash, never the account
 * id) on every licence answer; another account's answer wipes the history before anything of it is shown. The same
 * account signing back in keeps its own history.
 */
object AccountScope {
    private const val PREFS = "sabbaq_account_scope"
    private const val KEY_OWNER = "owner"
    private val lock = Any()

    /** True when [current] is a different account from the one the history was recorded for. */
    internal fun switched(previous: String?, current: String): Boolean = previous != null && previous != current

    fun onAccount(context: Context, accountKey: String?) {
        val key = accountKey ?: return
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val previous = prefs.getString(KEY_OWNER, null)
            if (previous == key) return
            if (switched(previous, key)) {
                val stats = OfferStatsStore.clear(context)
                val log = OfferDecisionLogStore.clear(context)
                val win = WinLedger.clear(context)
                // A store that could not be wiped keeps the old owner, so the next answer tries again.
                if (!stats || !log || !win) return
                app.sabbaq.ui.PaymentMarks.clear(context)
                // The first start and the idle streak are the account's (Gemini 279 #66): the new account has not started
                // Sabbaq yet, so its «Sabbaq is ready» reminder, its first-win help and its first-run choice of app apply.
                app.sabbaq.Settings.lastMonitoringStartedAtMs = 0L
                if (!app.sabbaq.notifications.SystemAlerts.forgetAccountReminders(context)) return
            }
            prefs.edit().putString(KEY_OWNER, key).commit()
        }
    }

    /** Account deletion: the history is gone, and so is its owner. */
    fun forget(context: Context) {
        synchronized(lock) {
            runCatching { context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_OWNER).commit() }
            app.sabbaq.ui.PaymentMarks.clear(context)
        }
    }
}

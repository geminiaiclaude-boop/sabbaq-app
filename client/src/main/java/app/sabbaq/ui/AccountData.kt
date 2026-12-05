package app.sabbaq.ui

import android.content.Context
import app.sabbaq.Settings
import app.sabbaq.stats.OfferDecisionLogStore
import app.sabbaq.stats.OfferStatsStore

/**
 * The conditions, the offer numbers and the decision history on this phone belong to the account that made them.
 * Signing out keeps them (the same driver usually signs back in); another account signing in on the same phone starts
 * clean instead of inheriting the first driver's conditions and seeing their history.
 */
object AccountData {
    private const val PREFS = "sabbaq_account_data"
    private const val KEY_OWNER = "data_account_id"

    /** Wipe only when the data has a known owner and another account signed in; data from before this check is adopted. */
    fun belongsToAnother(owner: String?, signedIn: String?): Boolean =
        !owner.isNullOrBlank() && !signedIn.isNullOrBlank() && owner != signedIn

    /** Called after every successful sign-in and session resume, before the panel opens. */
    fun adopt(context: Context, accountId: String?) {
        if (accountId.isNullOrBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val owner = runCatching { prefs.getString(KEY_OWNER, null) }.getOrNull()
        if (owner == accountId) return
        if (belongsToAnother(owner, accountId)) {
            // The sign-in that just happened already wrote the new account's paid period and consent; only the
            // previous account's data goes.
            val endsAt = Settings.subscriptionEndsAtMs
            // «Known subscriber» is the previous account's, never the new one's (audit A5-10: it hid the trial from a
            // new driver on a shared phone); nothing the sign-in writes sets it.
            val disclosure = Settings.a11yDisclosureAccepted
            val wiped = Settings.clearAccountData()
            Settings.subscriptionEndsAtMs = endsAt
            Settings.a11yDisclosureAccepted = disclosure
            val statsWiped = OfferStatsStore.clear(context)
            val historyWiped = OfferDecisionLogStore.clear(context)
            ZoneActivation.clear()
            val watchWiped = app.sabbaq.service.zones.ExcludeZoneAlerts.clear(context)
            // A wipe that did not complete keeps the old owner, so the next sign-in tries again.
            if (!(wiped && statsWiped && historyWiped && watchWiped)) return
        }
        runCatching { prefs.edit().putString(KEY_OWNER, accountId).commit() }
    }

    /** The account was deleted: its data went with it, so the next account adopts an empty phone. */
    fun forget(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_OWNER).commit()
        }
    }
}

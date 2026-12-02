package app.sabbaq.core

/**
 * The automatic reminders from install to daily use, raised on the phone even while the app is
 * closed (NotificationSyncJob): a driver who installed and stopped half-way, or who has not run
 * monitoring for days, hears from Sabbaq without the administration doing anything (owner,
 * 2026-11-03). Each reminder fires once per [Reminder.key]; the newest due one wins.
 */
object SetupReminders {
    enum class Reminder(val key: String) {
        SIGN_IN("sign_in"),
        FINISH_SETUP("finish_setup"),
        FIRST_START("first_start"),
        COME_BACK("come_back"),
    }

    data class Facts(
        val installedAtMs: Long,
        val signedIn: Boolean,
        val setupComplete: Boolean,
        val everStarted: Boolean,
        val monitoringOn: Boolean,
        val lastStartedAtMs: Long,
        val paidOrTrial: Boolean,
    )

    const val DAY_MS = 24L * 60 * 60 * 1000

    /** The reminder due now, or null; [shown] holds the keys (with their streak) already raised. */
    fun due(f: Facts, nowMs: Long, shown: Set<String>): Pair<Reminder, String>? {
        val age = nowMs - f.installedAtMs
        if (age < DAY_MS / 2) return null
        fun once(r: Reminder, tag: String = r.key) = if (tag in shown) null else r to tag
        return when {
            !f.signedIn -> once(Reminder.SIGN_IN, if (age >= 3 * DAY_MS) "sign_in_3" else "sign_in_1")
            !f.setupComplete -> once(Reminder.FINISH_SETUP, if (age >= 3 * DAY_MS) "finish_setup_3" else "finish_setup_1")
            !f.everStarted && f.paidOrTrial -> once(Reminder.FIRST_START)
            f.everStarted && !f.monitoringOn && f.paidOrTrial && nowMs - f.lastStartedAtMs >= 3 * DAY_MS ->
                // One per idle streak: the streak is named after the last start.
                once(Reminder.COME_BACK, "come_back_" + f.lastStartedAtMs / DAY_MS)
            else -> null
        }
    }

    /**
     * The reminders kept when another account signs in on this phone (Gemini 279 #66): signing in and the setup belong
     * to the phone, the first start and the idle streak to the account. The new account starts with no start of its own
     * (AccountScope), so without this its «Sabbaq is ready» never came: the previous account had used the tag.
     */
    fun keptForNewAccount(shown: Set<String>): Set<String> =
        shown.filterNot { it == Reminder.FIRST_START.key || it.startsWith(Reminder.COME_BACK.key + "_") }.toSet()
}

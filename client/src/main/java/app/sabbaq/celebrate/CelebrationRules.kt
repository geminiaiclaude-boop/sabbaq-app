package app.sabbaq.celebrate

import app.sabbaq.network.LicenseState
import app.sabbaq.network.SubscriptionSnapshot
import java.time.Instant

/** Every moment Sabbaq celebrates with the driver, each with its own ceremony. */
enum class Occasion {
    /** The free trial began. */
    TRIAL_STARTED,
    /** The first paid access on this account. */
    SUBSCRIBED,
    /** From the trial straight to a subscription. */
    UPGRADED,
    /** More days on a running subscription or trial: a transfer, a code, the administration, a referral. */
    EXTENDED,
    /** Access again after it had ended (expired, ended by the administration, suspended). */
    REACTIVATED,
    /** The first order Sabbaq accepted for the driver, confirmed by the ride app. */
    FIRST_ACCEPT,
    /** 10, 50, 100, 250, 500, 1000… confirmed accepts. */
    ACCEPT_MILESTONE,
}

/**
 * One celebration. [key] makes it happen once: the same occasion for the same end date or count
 * is never shown twice. [major] is the full-screen ceremony; the others are a short banner.
 */
data class CelebrationMoment(
    val occasion: Occasion,
    val until: Instant? = null,
    val addedDays: Int? = null,
    val count: Int? = null,
    /** The first accept's proof (Gemini 279 #40 «winProof»): how long Sabbaq took from the offer on screen to its tap. */
    val tapMs: Long? = null,
) {
    val key: String get() = "${occasion.name}:${until?.epochSecond?.div(DAY_S) ?: ""}:${count ?: ""}"

    val major: Boolean get() = when (occasion) {
        Occasion.EXTENDED -> (addedDays ?: 0) >= MAJOR_EXTENSION_DAYS
        Occasion.ACCEPT_MILESTONE -> (count ?: 0) >= MAJOR_MILESTONE
        else -> true
    }

    companion object {
        private const val DAY_S = 86_400L
        /** A month or more of new days is a ceremony; a referral's week is a banner. */
        const val MAJOR_EXTENSION_DAYS = 25
        const val MAJOR_MILESTONE = 100
    }
}

/** What the phone last knew of the account's access, to tell what just changed. */
data class AccessMark(
    val state: String,
    val proUntilMs: Long? = null,
    val trialUntilMs: Long? = null,
    val everPaid: Boolean = false,
    val everTrial: Boolean = false,
) {
    companion object {
        val NONE = AccessMark("none")
    }
}

/** Pure rules, unit-tested: which change of access, or which count, deserves which celebration. */
object CelebrationRules {
    private const val DAY_MS = 86_400_000L
    val MILESTONES = listOf(10, 50, 100, 250, 500, 1000, 2500, 5000, 10000)

    /** The access a snapshot shows at [nowMs]: «active», «trial» or «none». */
    fun mark(snapshot: SubscriptionSnapshot, phoneNowMs: Long, previous: AccessMark?): AccessMark {
        // The server's time of the answer when it gives one: a phone clock ahead of the end read the access as gone,
        // and its correction then as a «welcome back» (audit A4-19).
        val nowMs = snapshot.serverTime?.toEpochMilli() ?: phoneNowMs
        val pro = snapshot.proUntil?.toEpochMilli()
        val trial = snapshot.trialUntil?.toEpochMilli()
        val state = when {
            snapshot.state == LicenseState.ACTIVE && (pro == null || pro > nowMs) -> "active"
            snapshot.state == LicenseState.TRIAL && (trial == null || trial > nowMs) -> "trial"
            else -> "none"
        }
        return AccessMark(
            state = state, proUntilMs = pro, trialUntilMs = trial,
            everPaid = (previous?.everPaid ?: false) || state == "active",
            everTrial = (previous?.everTrial ?: false) || state == "trial",
        )
    }

    /** The celebration for going from [before] to [after], or null when nothing was gained. */
    fun detect(before: AccessMark, after: AccessMark): CelebrationMoment? = when (after.state) {
        "active" -> when (before.state) {
            "active" -> extension(before.proUntilMs, after.proUntilMs)
            "trial" -> CelebrationMoment(Occasion.UPGRADED, until = after.proUntilMs?.let(Instant::ofEpochMilli))
            else -> CelebrationMoment(if (before.everPaid) Occasion.REACTIVATED else Occasion.SUBSCRIBED,
                until = after.proUntilMs?.let(Instant::ofEpochMilli))
        }
        "trial" -> when (before.state) {
            "trial" -> extension(before.trialUntilMs, after.trialUntilMs)
            "active" -> null
            else -> CelebrationMoment(if (before.everTrial || before.everPaid) Occasion.REACTIVATED else Occasion.TRIAL_STARTED,
                until = after.trialUntilMs?.let(Instant::ofEpochMilli))
        }
        else -> null
    }

    /** At least a whole new day on the same access is an extension. */
    private fun extension(fromMs: Long?, toMs: Long?): CelebrationMoment? {
        if (fromMs == null || toMs == null) return null
        val added = toMs - fromMs
        if (added < DAY_MS - 60_000L) return null
        return CelebrationMoment(Occasion.EXTENDED, until = Instant.ofEpochMilli(toMs), addedDays = ((added + DAY_MS / 2) / DAY_MS).toInt())
    }

    /**
     * The accepts already counted for the account: the phone's own count, raised to the server's when the licence
     * answer carries it (`confirmed_accepts`), so a reinstall or a new phone does not celebrate «أول طلب» and the
     * milestones again (each gain once). Without the server's number it stays the phone's, as before.
     */
    fun seededCount(local: Int, server: Long?): Int = maxOf(local, (server ?: 0L).coerceIn(0L, Int.MAX_VALUE.toLong() - 1).toInt())

    /** The celebration for the [count]-th confirmed accept, if it is one. */
    fun accepts(count: Int, tapMs: Long? = null): CelebrationMoment? = when {
        count == 1 -> CelebrationMoment(Occasion.FIRST_ACCEPT, count = 1, tapMs = tapMs?.takeIf { it in 1..60_000 })
        count in MILESTONES -> CelebrationMoment(Occasion.ACCEPT_MILESTONE, count = count)
        else -> null
    }
}

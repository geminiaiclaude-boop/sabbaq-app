package app.sabbaq.celebrate

import app.sabbaq.network.LicenseState
import app.sabbaq.network.SubscriptionSnapshot
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which gain is celebrated, and only a gain (owner, 2026-11-03). */
class CelebrationRulesTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun snap(state: LicenseState, pro: Long? = null, trial: Long? = null) = SubscriptionSnapshot(
        state, Instant.ofEpochMilli(now), (pro ?: trial)?.let(Instant::ofEpochMilli), trial?.let(Instant::ofEpochMilli),
        pro?.let(Instant::ofEpochMilli), null, null, null)

    private fun mark(s: SubscriptionSnapshot, before: AccessMark? = null) = CelebrationRules.mark(s, now, before)

    private fun moment(before: AccessMark, after: SubscriptionSnapshot) = CelebrationRules.detect(before, mark(after, before))

    @Test fun a_new_driver_trial_is_the_trial_ceremony() {
        val m = moment(AccessMark.NONE, snap(LicenseState.TRIAL, trial = now + 3 * day))
        assertEquals(Occasion.TRIAL_STARTED, m!!.occasion)
        assertTrue(m.major)
    }

    @Test fun the_first_payment_and_the_upgrade_from_the_trial() {
        assertEquals(Occasion.SUBSCRIBED, moment(AccessMark.NONE, snap(LicenseState.ACTIVE, pro = now + 30 * day))!!.occasion)
        val onTrial = mark(snap(LicenseState.TRIAL, trial = now + day))
        assertEquals(Occasion.UPGRADED, moment(onTrial, snap(LicenseState.ACTIVE, pro = now + 30 * day))!!.occasion)
    }

    @Test fun more_days_are_an_extension_a_month_a_ceremony_a_week_a_banner() {
        val paid = mark(snap(LicenseState.ACTIVE, pro = now + 10 * day))
        val month = moment(paid, snap(LicenseState.ACTIVE, pro = now + 40 * day))!!
        assertEquals(Occasion.EXTENDED, month.occasion)
        assertEquals(30, month.addedDays)
        assertTrue(month.major)
        val week = moment(paid, snap(LicenseState.ACTIVE, pro = now + 17 * day))!!
        assertEquals(7, week.addedDays)
        assertFalse(week.major)
        val trial = mark(snap(LicenseState.TRIAL, trial = now + day))
        assertEquals(Occasion.EXTENDED, moment(trial, snap(LicenseState.TRIAL, trial = now + 4 * day))!!.occasion)
    }

    @Test fun access_back_after_it_ended_is_a_welcome_back() {
        val paidOnce = mark(snap(LicenseState.ACTIVE, pro = now + day))
        val ended = mark(snap(LicenseState.EXPIRED, pro = now - day), paidOnce)
        assertTrue(ended.everPaid)
        assertEquals(Occasion.REACTIVATED, moment(ended, snap(LicenseState.ACTIVE, pro = now + 30 * day))!!.occasion)
        val suspended = mark(snap(LicenseState.BANNED), paidOnce)
        assertEquals(Occasion.REACTIVATED, moment(suspended, snap(LicenseState.ACTIVE, pro = now + 30 * day))!!.occasion)
    }

    @Test fun nothing_gained_is_never_celebrated() {
        val paid = mark(snap(LicenseState.ACTIVE, pro = now + 30 * day))
        assertNull("the same answer again", moment(paid, snap(LicenseState.ACTIVE, pro = now + 30 * day)))
        assertNull("a few hours more", moment(paid, snap(LicenseState.ACTIVE, pro = now + 30 * day + 3_600_000)))
        assertNull("access ended", moment(paid, snap(LicenseState.EXPIRED, pro = now - day)))
        assertNull("suspended", moment(paid, snap(LicenseState.BANNED, pro = now + 30 * day)))
        assertNull("shortened", moment(paid, snap(LicenseState.ACTIVE, pro = now + 5 * day)))
        assertNull("subscriber put on a trial", moment(paid, snap(LicenseState.TRIAL, trial = now + 3 * day)))
        assertNull("an end already past", moment(AccessMark.NONE, snap(LicenseState.ACTIVE, pro = now - day)))
    }

    @Test fun the_first_accept_and_the_milestones() {
        assertEquals(Occasion.FIRST_ACCEPT, CelebrationRules.accepts(1)!!.occasion)
        assertNull(CelebrationRules.accepts(2))
        assertNull(CelebrationRules.accepts(11))
        assertFalse(CelebrationRules.accepts(10)!!.major)
        assertTrue(CelebrationRules.accepts(100)!!.major)
        assertEquals(1000, CelebrationRules.accepts(1000)!!.count)
    }

    @Test fun each_moment_has_its_own_key_so_it_happens_once() {
        val a = CelebrationMoment(Occasion.EXTENDED, until = Instant.ofEpochMilli(now + 30 * day), addedDays = 30)
        assertEquals(a.key, a.copy().key)
        assertEquals("the same end date within the day", a.key, a.copy(until = Instant.ofEpochMilli(now + 30 * day + 60_000)).key)
        assertNotEquals(a.key, a.copy(until = Instant.ofEpochMilli(now + 60 * day)).key)
        assertNotEquals(CelebrationRules.accepts(10)!!.key, CelebrationRules.accepts(50)!!.key)
    }
}

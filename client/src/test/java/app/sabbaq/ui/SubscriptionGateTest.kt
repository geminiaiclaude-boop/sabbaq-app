package app.sabbaq.ui

import app.sabbaq.network.LicenseState
import app.sabbaq.network.SubscriptionSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * The owner's sequence (2026-11-03): without access the work page is the reference app's
 * «انتهى اشتراكك» page — after the trial or subscription ends, when the administration suspends
 * or rejects the account, and when an end passes while the app stays open; an extension or an
 * approval lifts it.
 */
class SubscriptionGateTest {
    private val now = 1_800_000_000_000L
    private fun snap(state: LicenseState, until: Long?) = SubscriptionSnapshot(state, null, until?.let(Instant::ofEpochMilli), null, null, null, null, null)

    @Test fun no_access_from_the_server_shows_the_page() {
        for (s in listOf(LicenseState.EXPIRED, LicenseState.PENDING, LicenseState.UNREGISTERED, LicenseState.BANNED, LicenseState.REJECTED)) {
            assertTrue(s.name, SubscriptionGate.blocks(snap(s, null), now))
        }
    }

    @Test fun a_running_trial_or_subscription_does_not() {
        assertFalse(SubscriptionGate.blocks(snap(LicenseState.ACTIVE, now + 60_000), now))
        assertFalse(SubscriptionGate.blocks(snap(LicenseState.TRIAL, now + 60_000), now))
        assertFalse(SubscriptionGate.blocks(snap(LicenseState.ACTIVE, null), now))
    }

    @Test fun an_end_passing_while_the_app_is_open_shows_it_without_waiting_for_the_server() {
        assertTrue(SubscriptionGate.blocks(snap(LicenseState.TRIAL, now - 1), now))
        assertTrue(SubscriptionGate.blocks(snap(LicenseState.ACTIVE, now), now))
    }

    @Test fun no_answer_yet_or_another_phone_is_not_this_page() {
        assertFalse(SubscriptionGate.blocks(null, now))
        assertFalse(SubscriptionGate.blocks(snap(LicenseState.DEVICE_MISMATCH, null), now))
    }

    @Test fun the_page_tells_which_situation_it_is() {
        // A signed-in account the server still offers a trial gets it; nothing else does.
        assertEquals(true, AccessGap.trialWaiting(true, true, 3))
        assertEquals(false, AccessGap.trialWaiting(false, true, 3))
        assertEquals(false, AccessGap.trialWaiting(true, false, 3))
        assertEquals(false, AccessGap.trialWaiting(true, true, 0))
        assertEquals(false, AccessGap.trialWaiting(null, null, null))
        assertEquals(AccessGap.ENDED, AccessGap.of(LicenseState.EXPIRED))
        assertEquals(AccessGap.ENDED, AccessGap.of(LicenseState.TRIAL))
        // A pending account has its own page (Gemini 279 #261), with the first-access ways.
        assertEquals(AccessGap.PENDING, AccessGap.of(LicenseState.PENDING))
        assertEquals(true, AccessGap.PENDING.firstAccess && AccessGap.NEVER.firstAccess && !AccessGap.ENDED.firstAccess)
        assertEquals(AccessGap.NEVER, AccessGap.of(LicenseState.UNREGISTERED))
        assertEquals(AccessGap.NEVER, AccessGap.of(null))
        // A new account on a phone that spent its trial is told so, not asked to «renew» (owner, 2026-11-10).
        assertEquals(NeverReason.TRIAL_USED, AccessGap.neverReason(eligible = false, enabled = true))
        assertEquals(NeverReason.TRIAL_OFF, AccessGap.neverReason(eligible = false, enabled = false))
        assertEquals(NeverReason.NONE, AccessGap.neverReason(eligible = true, enabled = true))
        assertEquals(NeverReason.NONE, AccessGap.neverReason(eligible = null, enabled = null))
        // A suspended or rejected account is never offered a payment.
        assertEquals(AccessGap.CLOSED, AccessGap.of(LicenseState.BANNED))
        assertEquals(AccessGap.CLOSED, AccessGap.of(LicenseState.REJECTED))
    }

    @Test fun the_end_date_shown_is_the_paid_end_then_the_trial_then_the_lease() {
        val paid = Instant.ofEpochMilli(now - 3_000); val trial = Instant.ofEpochMilli(now - 2_000); val lease = Instant.ofEpochMilli(now - 1_000)
        assertEquals(paid, AccessGap.endedAt(SubscriptionSnapshot(LicenseState.EXPIRED, null, lease, trial, paid, null, null, null)))
        assertEquals(trial, AccessGap.endedAt(SubscriptionSnapshot(LicenseState.EXPIRED, null, lease, trial, null, null, null, null)))
        assertEquals(lease, AccessGap.endedAt(SubscriptionSnapshot(LicenseState.EXPIRED, null, lease, null, null, null, null, null)))
        assertNull(AccessGap.endedAt(null))
    }
}

package app.sabbaq.ui

import app.sabbaq.network.LicenseState
import app.sabbaq.network.SubscriptionSnapshot
import org.junit.Assert.assertFalse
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
}

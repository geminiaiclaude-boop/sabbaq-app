package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The subscription never blocks a tap through the network or a lost session (owner, 2026-10-28). */
class SnipingGateTest {
    private val now = 1_800_000_000_000L

    @Test
    fun a_saved_end_date_survives_a_restart_without_the_network() {
        // The old in-memory lease made every restart "license_invalid" until the server answered.
        assertTrue(SnipingGate.check(true, true, now + 3_600_000L, 0L, now).allowed)
    }

    @Test
    fun a_device_that_never_confirmed_a_subscription_is_refused() {
        assertEquals("subscription_unknown", SnipingGate.check(true, true, 0L, 0L, now).reason)
    }

    @Test
    fun a_saved_future_end_date_allows_taps_offline() {
        assertTrue(SnipingGate.check(true, true, now + 86_400_000L, now - 1000, now).allowed)
    }

    @Test
    fun only_a_passed_end_date_stops_taps() {
        assertEquals("subscription_expired", SnipingGate.check(true, true, now - 1, 0L, now).reason)
    }

    @Test
    fun a_tampered_build_never_taps_whatever_else_is_true() {
        val r = SnipingGate.check(true, true, now + 86_400_000L, 0L, now, tampered = true)
        assertFalse(r.allowed)
        assertEquals("app_tampered", r.reason)
        // The default is false, so a genuine build is unaffected.
        assertTrue(SnipingGate.check(true, true, now + 86_400_000L, 0L, now).allowed)
    }

    @Test
    fun the_drivers_switch_and_consent_decide_first() {
        assertEquals("service_paused", SnipingGate.check(false, true, now + 1000, 0L, now).reason)
        assertEquals("disclosure_required", SnipingGate.check(true, false, now + 1000, 0L, now).reason)
    }

    @Test
    fun turning_the_clock_back_past_two_hours_is_refused() {
        val back = SnipingGate.check(true, true, now + 1000, now + 3 * 3_600_000L, now)
        assertFalse(back.allowed)
        assertEquals("clock_tampered", back.reason)
        assertTrue(SnipingGate.check(true, true, now + 1000, now + 60_000L, now).allowed)
    }
    /** Audit A1-01: with the server time anchored, the clock held back offline does not stretch the paid period. */
    @Test fun a_clock_held_back_little_by_little_does_not_stretch_the_paid_period() {
        val ends = now + 10 * 60_000L
        // 30 minutes passed on the monotonic clock since the server said «now»; the wall clock was set back to stay before the end.
        val trusted = TrustedClock.now(now, 1_000L, 7, 1_000L + 30 * 60_000L, 7)
        val heldBack = SnipingGate.check(true, true, ends, now, now + 5 * 60_000L, trustedNowMs = trusted)
        assertEquals("subscription_expired", heldBack.reason)
        // Without an anchor (another boot) the gate is the wall clock's, as before.
        assertTrue(SnipingGate.check(true, true, ends, now, now + 5 * 60_000L, trustedNowMs = TrustedClock.now(now, 1_000L, 7, 90_000L, 8)).allowed)
    }

    /** Audit A1-01: a clock set ahead by mistake and put right does not refuse a paying driver. */
    @Test fun a_clock_set_ahead_then_put_right_refuses_nothing() {
        val ends = now + 30L * 86_400_000L
        val trusted = TrustedClock.now(now, 0L, 3, 60_000L, 3)
        val ahead = SnipingGate.check(true, true, ends, now, now + 5 * 3_600_000L, trustedNowMs = trusted)
        assertTrue(ahead.allowed)
        assertEquals("the newest-seen time moves with the anchored time, not the wrong clock", now + 60_000L, ahead.newestSeenMs)
        assertTrue(SnipingGate.check(true, true, ends, ahead.newestSeenMs, now + 120_000L, trustedNowMs = trusted).allowed)
        assertEquals("clock_tampered", SnipingGate.check(true, true, ends, now, 0L).reason)
    }

    @Test fun no_anchor_without_a_saved_one_or_with_the_monotonic_clock_behind() {
        assertEquals(null, TrustedClock.now(0L, 0L, 1, 5_000L, 1))
        assertEquals(null, TrustedClock.now(now, 9_000L, 1, 5_000L, 1))
        assertEquals(null, TrustedClock.now(now, 0L, -1, 5_000L, -1))
        assertEquals(now + 5_000L, TrustedClock.now(now, 0L, 1, 5_000L, 1))
    }
}

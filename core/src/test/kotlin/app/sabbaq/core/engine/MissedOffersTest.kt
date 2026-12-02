package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Field data 2026-11-02 (three Jeeny drivers): half-read offers, offers accepted by hand after
 * Sabbaq missed them, and a night of offers while monitoring was off.
 */
class MissedOffersTest {
    /** Field data 2026-11-06: 169 misses and 37 false «manual accepts» came from a trip's confirm dialog. */
    @Test fun a_screen_with_no_sign_of_an_offer_is_not_reported_as_a_missed_offer() {
        // «تأكيد» alone: no fare, no time.
        assertTrue(PartialFrame.notAnOffer("no_minutes", "p=0,m=0,a=1,aw=6,t=0,n=16"))
        // A fare alone: the wallet or earnings page.
        assertTrue(PartialFrame.notAnOffer("no_accept", "p=1,m=0,a=0,aw=-1,t=0,n=69"))
        // «قبول» is an offer even before its fare and time are drawn.
        assertFalse(PartialFrame.notAnOffer("no_minutes", "p=0,m=0,a=1,aw=9,as=1,t=0,n=16"))
        // A weak word beside an amount: Jeeny's home with its balance, the earnings or trip-history page
        // (2026-11-13: «confirm» ×9 and «عرض» ×3, none an offer); an offer's button always says «قبول».
        assertTrue(PartialFrame.notAnOffer("no_minutes", "p=1,m=0,a=1,aw=5,as=0,t=0,n=24"))
        assertTrue(PartialFrame.notAnOffer("no_minutes", "p=1,m=0,a=1,aw=4,as=0,t=0,n=62"))
        // «قبول» with a fare and no time yet is still part of an offer.
        assertFalse(PartialFrame.notAnOffer("no_minutes", "p=1,m=0,a=1,aw=9,as=1,t=0,n=62"))
        // Part of an offer was read.
        assertFalse(PartialFrame.notAnOffer("no_price", "p=0,m=1,a=1,aw=9,t=0,n=18"))
        assertFalse(PartialFrame.notAnOffer("no_accept", "p=1,m=1,a=0,aw=-1,t=0,n=19"))
        assertFalse(PartialFrame.notAnOffer("no_accept", "p=0,m=1,a=0,aw=-1,t=0,n=61"))
        // The dialog is still read again, in case it is an offer being drawn.
        assertTrue(PartialFrame.worthRereading("no_minutes", "p=0,m=0,a=1,aw=6,t=0,n=16"))
    }

    @Test fun a_half_read_offer_is_read_again_but_a_balance_screen_is_not() {
        // Accept seen, time missing (Jeeny's «يبعُد دقائق» before its number is drawn).
        assertTrue(PartialFrame.worthRereading("no_minutes", "p=1,m=0,a=1,aw=9,t=0,n=51"))
        // Accept seen, fare not drawn yet.
        assertTrue(PartialFrame.worthRereading("no_price", "p=0,m=1,a=1,aw=9,t=0,n=50"))
        // Fare and time without the accept control: the card is still being drawn.
        assertTrue(PartialFrame.worthRereading("no_accept", "p=1,m=1,a=0,aw=-1,t=0,n=19"))
        // Only a fare: the wallet balance («⃁ -10.63»), not an offer.
        assertFalse(PartialFrame.worthRereading("no_accept", "p=1,m=0,a=0,aw=-1,t=0,n=5"))
        // A trip screen, a map, or no detail at all.
        assertFalse(PartialFrame.worthRereading("no_minutes", "p=1,m=0,a=1,t=1,n=40"))
        assertFalse(PartialFrame.worthRereading("not_offer_screen", "p=0,m=0,a=0,t=0,n=12"))
        assertFalse(PartialFrame.worthRereading("no_minutes", null))
        assertEquals(3, EnginePolicy.Timing().rereadDelaysMs.size)
    }

    @Test fun a_trip_after_a_half_read_offer_and_no_tap_is_a_missed_offer() {
        val w = MissedOfferWatch()
        w.screen(1_000, "not_offer_screen", null)
        w.screen(2_000, "no_minutes", "p=1,m=0,a=1,t=0,n=51")
        val missed = w.tripScreen(10_000)
        assertEquals("manual_accept:no_minutes", missed?.reason)
        assertEquals("p=1,m=0,a=1,t=0,n=51", missed?.detail)
        // The same trip's next frames are not counted again.
        assertNull(w.tripScreen(11_000))
    }

    @Test fun a_trip_sabbaq_tapped_or_the_driver_chose_against_the_conditions_is_not_missed() {
        val tapped = MissedOfferWatch()
        tapped.screen(1_000, "not_offer_screen", null)
        tapped.offerSeen(2_000)
        tapped.tapped(2_100)
        assertNull(tapped.tripScreen(5_000))

        val rejected = MissedOfferWatch()
        rejected.screen(1_000, "no_minutes", "p=1,m=0,a=1,t=0")
        rejected.offerSeen(2_000)
        rejected.rejected(2_050)
        assertNull(rejected.tripScreen(9_000))
    }

    @Test fun a_trip_with_no_offer_seen_at_all_is_an_unseen_offer() {
        val w = MissedOfferWatch()
        w.screen(1_000, "not_offer_screen", null)
        assertEquals("manual_accept:unseen", w.tripScreen(30_000)?.reason)
    }

    @Test fun back_on_the_same_trip_after_another_screen_is_no_new_accept() {
        // Field data 2026-11-13..16: a trip screen two minutes before each of these «unseen» accepts.
        val w = MissedOfferWatch()
        w.screen(1_000, "not_offer_screen", null)
        w.offerSeen(2_000); w.tapped(2_100)
        assertNull(w.tripScreen(5_000))
        w.screen(60_000, "not_offer_screen", null)
        assertNull("the same trip, 2 minutes later", w.tripScreen(5_000 + 120_000))
        // Long after the last trip screen, with nothing seen, it is a new trip again.
        w.screen(400_000, "not_offer_screen", null)
        assertEquals("manual_accept:unseen", w.tripScreen(400_000 + MissedOfferWatch.TRIP_GAP_MS + 1)?.reason)
    }

    @Test fun an_accept_after_a_read_found_no_window_names_it() {
        // The lock screen's offer: the read failed for want of a window a second before the trip.
        val w = MissedOfferWatch()
        w.screen(1_000, "not_offer_screen", null)
        w.failed(29_000)
        assertEquals("manual_accept:no_window", w.tripScreen(30_000)?.reason)
    }

    @Test fun a_trip_already_under_way_at_the_start_or_long_after_the_miss_is_not_counted() {
        assertNull(MissedOfferWatch().tripScreen(5_000))
        val late = MissedOfferWatch()
        late.screen(1_000, "no_price", "p=0,m=1,a=1,t=0")
        // Beyond the 90 s window the miss is not the trip's offer; nothing else was seen either.
        assertEquals("manual_accept:unseen", late.tripScreen(1_000 + MissedOfferWatch.WINDOW_MS + 1)?.reason)
    }

    @Test fun a_half_read_offer_ends_a_trip_in_the_funnel() {
        // The clock starts after zero, as uptime does on a phone: 0 is the funnel's "no trip" mark.
        var now = 1_000L
        val funnel = AcceptanceFunnel { now }
        funnel.activeRide()
        now = 61_000
        assertTrue("a plain screen during a trip is a trip screen", funnel.readMiss("not_offer_screen"))
        // Before: every half-read offer after a trip counted as a trip screen until a full read.
        assertFalse(funnel.readMiss("no_minutes", partialOffer = true))
    }

    @Test fun the_reminder_comes_once_per_stop_and_only_for_a_paying_driver_with_consent() {
        val wall = 1_000_000L
        assertTrue(PausedReminderPolicy.due(false, 0L, 10L, wall + 1, wall, true))
        assertFalse("not again within the hour", PausedReminderPolicy.due(true, 10L, 10L + PausedReminderPolicy.REPEAT_GAP_MS - 1, wall + 1, wall, true))
        assertTrue("again every hour while stopped", PausedReminderPolicy.due(true, 10L, 10L + PausedReminderPolicy.REPEAT_GAP_MS, wall + 1, wall, true))
        assertFalse("not within 30 minutes", PausedReminderPolicy.due(false, 10L, 10L + PausedReminderPolicy.GAP_MS - 1, wall + 1, wall, true))
        assertTrue(PausedReminderPolicy.due(false, 10L, 10L + PausedReminderPolicy.GAP_MS, wall + 1, wall, true))
        assertFalse("no subscription", PausedReminderPolicy.due(false, 0L, 10L, wall, wall, true))
        assertFalse("no consent", PausedReminderPolicy.due(false, 0L, 10L, wall + 1, wall, false))
    }

    @Test fun an_offer_read_in_many_frames_is_new_once() {
        // The driver page showed 575 «offers» for 60 offers: every frame was counted (2026-11-02).
        var now = 0L
        val funnel = AcceptanceFunnel { now }
        val firsts = (1..10).count { now += 500; funnel.offer("same-card") }
        assertEquals(1, firsts)
        assertTrue(funnel.offer("next-card"))
    }

    @Test fun a_manual_accept_sample_has_its_own_signature() {
        val sig = "0123456789abcdef"
        val manual = ScreenSampler.manualSignature(sig)
        assertNotEquals(sig, manual)
        assertTrue(Regex("^[0-9a-f]{16}$").matches(manual))
        assertEquals(manual, ScreenSampler.manualSignature(sig))
    }
}

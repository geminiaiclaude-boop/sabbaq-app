package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reference engine's payment, rating and wait-&-save filters (reference engine notes). */
class PaymentRatingWaitSaveTest {
    private fun ride(payment: Payment = Payment.UNKNOWN, rating: Double? = null, waitAndSave: Boolean = false, seen: Boolean = payment != Payment.UNKNOWN) =
        ParsedRide(price = 20.0, minutes = 4, acceptNode = FakeNode(text = "قبول"), addressAmbiguous = true,
            payment = payment, paymentSeen = seen, rating = rating, waitAndSave = waitAndSave)

    @Test
    fun cash_only_rejects_card_and_passes_unknown_unless_asked() {
        val cash = EngineConfig(paymentFilterMode = PaymentMode.CASH)
        assertTrue(DecisionEngine.decide(ride(Payment.CASH), cash).accept)
        assertEquals("payment_not_cash", DecisionEngine.decide(ride(Payment.CARD), cash).reason)
        assertTrue(DecisionEngine.decide(ride(Payment.UNKNOWN), cash).accept)
        // «Reject if unknown» refuses an offer whose payment words Sabbaq could not settle (both on one card)...
        assertEquals("payment_unknown_reject", DecisionEngine.decide(ride(seen = true), cash.copy(paymentRejectOnUnknown = true)).reason)
    }

    // Production 2026-11-24 (owner: «مشكلة في سباق وليس من السايق او جيني»): Jeeny 24.1's offer card names no payment, so a
    // cash-only driver with «reject if unknown» had every Jeeny offer refused. An offer that says nothing of its payment
    // is never refused for it, whatever the setting; one that does still is.
    @Test fun an_offer_naming_no_payment_is_never_refused_for_it() {
        val strict = EngineConfig(paymentFilterMode = PaymentMode.CASH, paymentRejectOnUnknown = true)
        assertTrue(DecisionEngine.decide(ride(Payment.UNKNOWN, seen = false), strict).accept)
        assertTrue(DecisionEngine.decide(ride(Payment.UNKNOWN, seen = false), strict.copy(paymentFilterMode = PaymentMode.CARD)).accept)
        assertEquals("payment_not_cash", DecisionEngine.decide(ride(Payment.CARD), strict).reason)
        // The real Jeeny 24.1 card (fleet sample 476): no payment word anywhere on it.
        val card = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(description = "ride_offer_screen_root", rect = Bounds(0, 900, 1080, 2400), children = listOf(
                FakeNode(description = "ride_offer_card_earnings", rect = Bounds(0, 1366, 1080, 1834)),
                FakeNode("يبعُد 1 دقائق", rect = Bounds(210, 1146, 1080, 1281)),
                FakeNode("ستربح", rect = Bounds(236, 1500, 600, 1550)),
                FakeNode("⃁ 5.44", rect = Bounds(236, 1559, 912, 1649)),
                FakeNode("مشوار داخل المدينة", rect = Bounds(0, 1700, 600, 1760)),
                FakeNode(className = "android.view.View", isClickable = true, rect = Bounds(60, 2136, 1020, 2280),
                    children = listOf(FakeNode("قبول العرض", rect = Bounds(401, 2167, 680, 2249))))))))
        val read = JeenyScreenReader(strict) { 0L }.read(card, 2400)!!
        assertEquals(Payment.UNKNOWN, read.payment)
        assertTrue(!read.paymentSeen)
        assertTrue(DecisionEngine.decide(read, strict).accept)
    }

    @Test
    fun card_only_rejects_cash() {
        assertEquals("payment_not_card", DecisionEngine.decide(ride(Payment.CASH), EngineConfig(paymentFilterMode = PaymentMode.CARD)).reason)
    }

    @Test
    fun rating_and_wait_and_save_apply_to_bolt_only() {
        val cfg = EngineConfig(ratingFilterEnabled = true, minRating = 4.5, waitSaveFilterMode = WaitSaveMode.EXCLUDE)
        assertTrue("Jeeny never reads them", DecisionEngine.decide(ride(rating = 3.0, waitAndSave = true), cfg).accept)
        assertEquals("rating_below_min", DecisionEngine.decide(ride(rating = 3.0), cfg, isBolt = true).reason)
        assertEquals("wait_save_filtered", DecisionEngine.decide(ride(rating = 4.8, waitAndSave = true), cfg, isBolt = true).reason)
        assertTrue(DecisionEngine.decide(ride(rating = null), cfg, isBolt = true).accept)
        assertEquals("rating_unknown_reject", DecisionEngine.decide(ride(), cfg.copy(ratingRejectOnUnknown = true), isBolt = true).reason)
    }

    @Test
    fun the_reader_detects_payment_only_when_a_payment_filter_is_on() {
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "يبعد 3 دقائق", rect = row(1400)),
            FakeNode(text = "⃁ 20", rect = row(1500)),
            FakeNode(text = "نقدًا", rect = row(1600)),
            FakeNode(text = "قبول العرض", isClickable = true, rect = row(2200)),
        ))
        assertEquals(Payment.UNKNOWN, JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)!!.payment)
        assertEquals(Payment.CASH, JeenyScreenReader(EngineConfig(paymentFilterMode = PaymentMode.CASH)) { 0L }.read(root, 2400)!!.payment)
        assertNull(JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)!!.rating)
    }
}

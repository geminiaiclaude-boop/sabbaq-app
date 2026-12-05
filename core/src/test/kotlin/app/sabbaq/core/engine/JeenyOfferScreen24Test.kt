package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Screens built from the decompiled Jeeny driver app 24.1.0 (RideOfferScreen, RideOfferUpsellSection). */
class JeenyOfferScreen24Test {
    private fun row(y: Int) = Bounds(40, y, 1040, y + 80)

    private fun button(text: String, clickable: Boolean = true) =
        FakeNode(text = text, className = "android.widget.Button", isClickable = clickable, rect = Bounds(80, 2180, 1000, 2280))

    private fun screen(vararg nodes: FakeNode) = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = nodes.toList())

    private fun read(root: FakeNode) = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)

    @Test fun the_fare_inside_the_accept_button_is_read() {
        for ((label, fare) in listOf("قبول العرض | 25.50 ر.س" to 25.5, "قبول العرض | ⃁ 25.50" to 25.5, "Accept Offer | 34.50 SAR" to 34.5, "Accept Offer | 34.50 SR" to 34.5, "قبول العرض | JOD 4.57" to 4.57)) {
            val ride = read(screen(FakeNode(text = "يبعُد 4 دقائق", rect = row(1400)), button(label)))
            assertNotNull(label, ride?.acceptNode)
            assertEquals(label, fare, ride!!.price!!, 0.001)
            assertEquals(label, 4, ride.minutes)
        }
    }

    @Test fun a_fare_equal_to_the_minutes_is_still_the_fare() {
        for (label in listOf("Accept Offer | 4 SR", "قبول العرض | 4")) {
            val ride = read(screen(FakeNode(text = "يبعُد 4 دقائق", rect = row(1400)), button(label)))
            assertEquals(label, 4.0, ride!!.price!!, 0.001)
        }
    }

    @Test fun a_weak_word_further_down_never_replaces_the_accept_button() {
        val accept = button("قبول العرض")
        val ride = read(screen(FakeNode(text = "يبعُد 4 دقائق", rect = row(1400)), FakeNode(text = "⃁ 25.50", rect = row(1500)), accept,
            FakeNode(text = "عرض التفاصيل", isClickable = true, rect = Bounds(80, 2300, 1000, 2380))))
        assertSame(accept, ride!!.acceptNode)
    }

    @Test fun only_a_fare_after_the_bar_counts_as_the_fare() {
        for (label in listOf("قبول العرض | 4 دقائق", "Accept Offer | 3 km", "تأكيد | 25")) {
            val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(screen(FakeNode(text = "يبعُد 4 دقائق", rect = row(1400)), button(label)), 2400)
            assertEquals(label, null, ride?.price)
        }
    }

    @Test fun invisible_direction_marks_do_not_hide_the_fare() {
        val ride = read(screen(
            FakeNode(text = "‎5 mins away‏", rect = row(1400)),
            FakeNode(text = "\u202A\u2066⃁ 25.50\u2069\u202C", rect = row(1500)),
            button("Accept Offer"),
        ))
        assertEquals(25.5, ride!!.price!!, 0.001)
        assertEquals(5, ride.minutes)
    }

    @Test fun the_net_payout_note_is_never_taken_for_the_destination() {
        for (note in listOf("This is your net payout offer service fees", "صافي أرباحك بعد خصم رسوم الخدمة", "You'll get", "ستحصل على")) {
            val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(screen(
                FakeNode(text = "يبعُد 4 دقائق", rect = row(1300)),
                FakeNode(text = "حي العليا، الرياض", rect = row(1400)),
                FakeNode(text = "مطار الملك خالد الدولي", rect = row(1500)),
                FakeNode(text = "⃁ 25.50", rect = row(1600)),
                FakeNode(text = note, rect = row(1700)),
                button("قبول العرض"),
            ), 2400, collectAddresses = true)
            assertEquals(note, "مطار الملك خالد الدولي", ride!!.destination)
            assertFalse(note, ride.addresses.contains(note))
        }
    }

    /** In the floating offer window the card itself is clickable and only opens the app. */
    @Test fun a_tap_never_climbs_to_the_clickable_offer_card() {
        val label = button("قبول العرض", clickable = false)
        val card = FakeNode(isClickable = true, rect = Bounds(0, 1200, 1080, 2400), children = listOf(
            FakeNode(text = "يبعُد 4 دقائق", rect = row(1300)),
            FakeNode(text = "⃁ 25.50", rect = row(1600)),
            label,
        ))
        val ride = read(screen(card))
        assertSame(label, ride!!.acceptNode)
        assertNotNull(ride.clickY)
    }

    @Test fun a_district_named_like_the_net_payout_word_stays_an_address() {
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(screen(
            FakeNode(text = "يبعُد 4 دقائق", rect = row(1300)),
            FakeNode(text = "حي العليا، الرياض", rect = row(1400)),
            FakeNode(text = "حي الصافية، الرياض", rect = row(1500)),
            FakeNode(text = "⃁ 25.50", rect = row(1600)),
            button("قبول العرض"),
        ), 2400, collectAddresses = true)
        assertEquals("حي الصافية، الرياض", ride!!.destination)
    }

    @Test fun a_tap_still_climbs_to_the_button_around_its_label() {
        val label = FakeNode(text = "قبول العرض", rect = Bounds(300, 2200, 800, 2260))
        val box = FakeNode(isClickable = true, rect = Bounds(80, 2180, 1000, 2280), children = listOf(label))
        val ride = read(screen(FakeNode(text = "يبعُد 4 دقائق", rect = row(1300)), FakeNode(text = "⃁ 25.50", rect = row(1600)), box))
        assertSame(box, ride!!.acceptNode)
    }

    @Test fun jeenys_trip_controls_confirm_an_accepted_offer() {
        for (word in listOf("I Arrived", "Start Journey", "Charge Ride", "Yes, Boarded")) {
            assertTrue(word, PostAcceptVerifier.verify(screen(FakeNode(text = word, rect = row(2000)))) is PostAcceptOutcome.Confirmed)
        }
    }
}

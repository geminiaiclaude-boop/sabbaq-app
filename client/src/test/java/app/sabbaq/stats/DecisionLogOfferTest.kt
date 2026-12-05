package app.sabbaq.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A driver asked where an accepted ride was going («منين لفين»): the accepted row said only «قُبل». The outcome row now
 * carries its offer: the newest matched offer of the same app in the last two minutes.
 */
class DecisionLogOfferTest {
    private fun matched(t: Long, profile: String = "jeeny", to: String = "الروضة، جدة", from: String? = "الحمراء") =
        OfferDecisionLogEntry(t, profile, DecisionLogOutcome.MATCHED, price = 5.67, minutes = 6, destination = to, pickup = from)

    @Test fun the_outcome_takes_the_offer_it_belongs_to() {
        val rows = listOf(matched(1_000, to = "قديمة"), matched(50_000))
        val offer = OfferDecisionLogStore.offerOf(rows, "jeeny", 60_000)!!
        assertEquals("الروضة، جدة", offer.destination)
        assertEquals("الحمراء", offer.pickup)
        assertEquals(5.67, offer.price!!, 0.0)
    }

    @Test fun another_app_or_an_old_offer_is_not_it() {
        assertNull(OfferDecisionLogStore.offerOf(listOf(matched(50_000, profile = "bolt")), "jeeny", 60_000))
        assertNull(OfferDecisionLogStore.offerOf(listOf(matched(0)), "jeeny", 200_000))
        assertNull("a rejected offer is no accepted ride's", OfferDecisionLogStore.offerOf(
            listOf(OfferDecisionLogEntry(50_000, "jeeny", DecisionLogOutcome.REJECTED, destination = "x")), "jeeny", 60_000))
    }

    @Test fun rows_written_before_keep_reading() {
        val old = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            .decodeFromString<List<OfferDecisionLogEntry>>("""[{"timestampEpochMs":1,"profileId":"jeeny","outcome":"ACCEPTED_CONFIRMED"}]""")
        assertNull(old.single().pickup)
    }
}

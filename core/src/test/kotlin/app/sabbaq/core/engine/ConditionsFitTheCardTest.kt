package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Owner 2026-11-24: nothing is missing from Jeeny or the driver; every condition fits the real offer card. Found by
 * running every condition on 175 fleet Jeeny 24.1 cards (scripts/engine_repair/condition_replay.sh) with the live policy.
 */
class ConditionsFitTheCardTest {
    // The live screen profile of policy v5/v7, as published.
    private val live = EnginePolicy.parse(Json.parseToJsonElement("""{"version":7,"body":{"schema":5,"profiles":[{"id":"jeeny_24_1_no_minutes",
        "app":"jeeny","kind":"offer","mode":"live","when":[{"starts":"قبول العرض"},{"starts":"يبعُد","contains":"دقائق"}],
        "price":{"find":[{"region":[0.45,0.85],"contains":"⃁"}],"take":"currency_number","range":[1,800]},
        "accept":{"find":[{"cls":"TextView","text":"قبول العرض"}],"climb":2,"point":"label","max_share":0.25},
        "minutes":{"find":[{"starts":"يبعُد","contains":"دق"}],"take":"number","range":[0,120]},
        "versions":{"to":"24.1.99","from":"24.1.0"}}]}}""") as JsonObject).getOrThrow()

    /** Fleet cards 250 and 462: the earnings not drawn yet, both addresses on the card. */
    private fun cardBeforeTheFare(withFare: Boolean) = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOfNotNull(
        FakeNode("يبعُد 9 دقائق", rect = Bounds(210, 1146, 1080, 1281)),
        FakeNode("يبعُد 7٫6كم", rect = Bounds(210, 1290, 1080, 1340)),
        FakeNode("Al-Ruwais - Al Kurnaysh Branch Road", rect = Bounds(0, 1882, 936, 1955)),
        FakeNode("الامير ماجد الفرعي JCMA7283", rect = Bounds(0, 2015, 936, 2088)),
        if (withFare) FakeNode("⃁ 21.40", rect = Bounds(236, 1559, 912, 1649)) else null,
        FakeNode(className = "android.view.View", isClickable = true, rect = Bounds(60, 2136, 1020, 2280),
            children = listOf(FakeNode("قبول العرض", className = "android.widget.TextView", rect = Bounds(401, 2167, 680, 2249)))),
    ))

    /** Jeeny 24.1 before and after its route arrives: «يبعُد  دقائق» first, the number a moment later (ride_offer_eta). */
    private fun card(minutes: String, bonus: Boolean = false) = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOfNotNull(
        FakeNode(minutes, rect = Bounds(210, 1146, 1080, 1281)),
        FakeNode("ستربح", rect = Bounds(873, 1450, 996, 1523)),
        FakeNode("⃁ 12.75", rect = Bounds(236, 1559, 912, 1649)),
        if (bonus) FakeNode("⃁ 5.31 مكافأة", rect = Bounds(236, 1660, 912, 1720)) else null,
        FakeNode("حي مدائن الفهد - Abbad Ibn Qays, JIMA3211", rect = Bounds(0, 1882, 936, 1955)),
        FakeNode("Suleiman Ibn Sard JBSA2696", rect = Bounds(182, 2015, 936, 2088)),
        FakeNode(className = "android.view.View", isClickable = true, rect = Bounds(60, 2136, 1020, 2280),
            children = listOf(FakeNode("قبول العرض", className = "android.widget.TextView", rect = Bounds(401, 2167, 680, 2249)))),
    ))

    @Test fun a_time_condition_is_decided_on_the_number_jeeny_writes_a_moment_later() {
        val cfg = EngineConfig(policy = live, timeEnabled = true, maxTime = 5)
        var why: String? = null
        assertNull(read(card("يبعُد  دقائق"), cfg) { _, d -> why = d })
        assertEquals("wait=number", why)
        assertEquals(4, read(card("يبعُد 4 دقائق"), cfg)!!.minutes)
        // Without a time condition the first frame is decided at once: nothing waits.
        assertNotNull(read(card("يبعُد  دقائق"), EngineConfig(policy = live)))
    }

    /** Audit M-6: the minutes a live profile reads are known minutes, not the built-in reader's «unknown». */
    @Test fun minutes_the_profile_reads_are_known_minutes() {
        // The built-in reader calls the card's «يبعُد  دقائق» unknown minutes (policy reading); the profile reads 7 elsewhere.
        val p = EnginePolicy.parse(Json.parseToJsonElement("""{"version":7,"body":{"schema":5,"reading":{"jeeny_missing_minutes":"unknown"},
            "profiles":[{"id":"eta","app":"jeeny","mode":"live","when":[{"starts":"قبول العرض"}],
            "accept":{"find":[{"cls":"TextView","text":"قبول العرض"}],"climb":2,"point":"label","max_share":0.25},
            "minutes":{"find":[{"starts":"ETA"}],"take":"number","range":[0,120]}}]}}""") as JsonObject).getOrThrow()
        val screen = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode("يبعُد  دقائق", rect = Bounds(210, 1146, 1080, 1281)),
            FakeNode("ETA 7", rect = Bounds(210, 1290, 1080, 1340)),
            FakeNode("⃁ 12.75", rect = Bounds(236, 1559, 912, 1649)),
            FakeNode(className = "android.view.View", isClickable = true, rect = Bounds(60, 2136, 1020, 2280),
                children = listOf(FakeNode("قبول العرض", className = "android.widget.TextView", rect = Bounds(401, 2167, 680, 2249)))),
        ))
        val ride = read(screen, EngineConfig(policy = p))!!
        assertEquals(7, ride.minutes)
        assertEquals("known minutes are never decided as unknown", false, ride.minutesSource == "unknown")
    }

    @Test fun the_bonus_is_added_to_the_earnings() {
        // Owner 2026-11-24: the bonus is paid on top (fleet cards 411/412: «⃁ 12.75» and «⃁ 5.31 مكافأة»).
        assertEquals(18.06, read(card("يبعُد 4 دقائق", bonus = true), EngineConfig())!!.price!!, 1e-9)
        assertEquals(18.06, read(card("يبعُد 4 دقائق", bonus = true), EngineConfig(policy = live))!!.price!!, 1e-9)
        assertEquals(12.75, read(card("يبعُد 4 دقائق"), EngineConfig(policy = live))!!.price!!, 1e-9)
    }

    private fun read(card: FakeNode, cfg: EngineConfig, miss: ((String, String?) -> Unit)? = null) =
        RideApps.read(RideApp.JEENY, card, 2400, cfg, null, { 0L }, collectAddresses = true, minutesSettled = true, onMiss = miss, appVersion = "24.1.0")

    @Test fun the_offer_keeps_the_addresses_on_the_card_when_the_profile_reads_it() {
        // With no price condition the frame is an offer: its destination is the one the card writes.
        val ride = read(cardBeforeTheFare(withFare = false), EngineConfig(policy = live, snipingNoDest = false))
        assertNotNull(ride)
        assertEquals("الامير ماجد الفرعي JCMA7283", ride!!.destination)
    }

    @Test fun a_price_condition_waits_for_the_fare_instead_of_deciding_without_it() {
        val cfg = EngineConfig(policy = live, priceEnabled = true, minPrice = 15.0)
        var why: String? = null
        assertNull(read(cardBeforeTheFare(withFare = false), cfg) { r, _ -> why = r })
        assertEquals("no_price", why)
        // Once the fare is drawn the same card is decided on it.
        val ride = read(cardBeforeTheFare(withFare = true), cfg)!!
        assertEquals(21.40, ride.price!!, 1e-9)
        assertEquals("الامير ماجد الفرعي JCMA7283", ride.destination)
    }
}

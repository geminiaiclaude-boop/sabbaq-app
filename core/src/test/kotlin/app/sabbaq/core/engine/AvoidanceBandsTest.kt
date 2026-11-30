package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 32-06: avoid ranges merge, cap, expire, reject alone, and never on a value not read. */
class AvoidanceBandsTest {
    private val now = 1_000_000L

    @Test fun similar_is_ten_percent_around_the_fare_or_a_minute_around_the_time() {
        val p = AvoidanceBands.similar(10.0, 4, 0L, now)!!
        assertEquals(AvoidanceBands.PRICE, p.kind); assertEquals(9.0, p.from, 1e-9); assertEquals(11.0, p.to, 1e-9)
        val t = AvoidanceBands.similar(null, 4, 0L, now)!!
        assertEquals(3.0, t.from, 1e-9); assertEquals(5.0, t.to, 1e-9)
        assertNull(AvoidanceBands.similar(null, null, 0L, now))
    }

    @Test fun overlaps_merge_and_the_list_is_capped() {
        var list = AvoidanceBands.add(emptyList(), AvoidBand("price", 9.0, 11.0, 0L, 1), now)
        list = AvoidanceBands.add(list, AvoidBand("price", 10.5, 12.0, 0L, 2), now)
        assertEquals(1, list.size); assertEquals(12.0, list[0].to, 1e-9)
        repeat(20) { list = AvoidanceBands.add(list, AvoidBand("price", 100.0 + it * 10, 105.0 + it * 10, 0L, 10L + it), now) }
        assertEquals(AvoidanceBands.MAX, list.size)
    }

    @Test fun a_band_rejects_alone_ends_on_time_and_never_on_unread_values() {
        val band = AvoidBand("price", 9.0, 11.0, untilMs = now + 1000)
        val cfg = EngineConfig(priceEnabled = true, minPrice = 5.0, logicMode = LogicMode.OR, timeEnabled = true, maxTime = 30,
            avoidBandsJson = AvoidanceBands.encode(listOf(band)))
        val at = DecisionEngine.conditions(ParsedRide(price = 10.0, minutes = 3), cfg)
        // Inside the range now (the test clock is the phone's: the band ends in the future of a real clock only if set so).
        val active = AvoidanceBands.rejecting(listOf(band), 10.0, 3, now)
        assertTrue(active != null)
        assertNull(AvoidanceBands.rejecting(listOf(band), 10.0, 3, now + 2000))
        assertNull(AvoidanceBands.rejecting(listOf(band), null, 3, now))
        // The real clock is past the band's end: the decision is the driver's conditions as before.
        assertTrue(at.accept)
        val always = cfg.copy(avoidBandsJson = AvoidanceBands.encode(listOf(band.copy(untilMs = 0L))))
        assertEquals("avoid_band_price", DecisionEngine.conditions(ParsedRide(price = 10.0, minutes = 3), always).reason)
        assertTrue(always.anyFilterActive)
    }

    @Test fun a_broken_list_is_no_band() {
        assertTrue(AvoidanceBands.parse("{oops").isEmpty())
        assertTrue(AvoidanceBands.parse("[{\"kind\":\"x\",\"from\":1,\"to\":2}]").isEmpty())
    }
}

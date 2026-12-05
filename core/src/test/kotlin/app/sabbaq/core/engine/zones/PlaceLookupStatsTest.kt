package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.ParsedRide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the live engine placed each new destination and how fast (owner, 2026-11-22; 0119). */
class PlaceLookupStatsTest {
    private val cache = PoiIndex.parse("""{"برج المملكه":{"lat":24.711,"lng":46.674},"abdul rahman bin owf st":{"lat":24.77,"lng":46.76}}""")!!
    private val airport = """[{"name":"المطار","active":true,"points":[[24.94,46.69],[24.94,46.73],[24.97,46.73],[24.97,46.69]]}]"""
    private val cfg = EngineConfig(destExcludeZonesEnabled = true, destExcludeZonesJson = airport, priceEnabled = false, timeEnabled = false)

    private val env = object : ZoneEnvironment {
        override fun driverLocation() = doubleArrayOf(24.75, 46.70)
        override fun poiIndex() = cache
        override fun requestGeocode(text: String) {}
        override fun nowMs() = 1_000_000L
    }

    private fun ride(dest: String) = ParsedRide(price = 20.0, minutes = 4, destination = dest, addressAmbiguous = false)

    @Test fun each_new_address_counts_once_by_where_it_was_placed() {
        val stats = PlaceLookupStats()
        var clock = 0L
        val engine = ZoneEngine(env, stats) { clock.also { clock += 2_000_000L } }
        engine.evaluate(ride("برج المملكه"), cfg, true, null)
        engine.evaluate(ride("برج المملكه"), cfg, true, null)
        engine.evaluate(ride("Abdul Rahman Ibn Awf Rd"), cfg, true, null)
        engine.evaluate(ride("مكان لا يعرفه احد تماما"), cfg, true, null)
        val words = stats.drain()!!
        assertTrue(words, words.startsWith("n=3,ex=2,fz=0,cd=0,no=1"))
        assertTrue("every lookup timed, 2 ms each, the repeated address answered from the zone memory: $words", ",t1=0,t5=3,t20=0,tx=0" in words)
        assertTrue("telemetry detail rules", Regex("^[a-z0-9_.:=,-]{1,96}$").matches(words))
        assertNull("drained: nothing until the next lookup", stats.drain())
        engine.evaluate(ride("برج المملكه"), cfg, true, null)
        // An address seen before is answered from the zone memory: no new address and no lookup to time.
        assertNull("an address seen before is no lookup", stats.drain())
    }

    @Test fun nothing_is_counted_when_no_zone_needs_the_place_or_for_an_engine_without_stats() {
        val stats = PlaceLookupStats()
        ZoneEngine(env, stats).evaluate(ride("برج المملكه"), EngineConfig(priceEnabled = false, timeEnabled = false), true, null)
        assertNull(stats.drain())
        ZoneEngine(env).evaluate(ride("برج المملكه"), cfg, true, null)
        assertNull(stats.drain())
    }

    @Test fun the_memory_of_seen_addresses_is_bounded() {
        val stats = PlaceLookupStats(remember = 2)
        listOf("a", "b", "c", "a").forEach { stats.record(it, PlaceLookupStats.Outcome.NONE, 10) }
        assertTrue("«a» fell out of the two remembered and counts again", stats.drain()!!.startsWith("n=4,"))
        assertEquals(3, PlaceLookupStats.TIME_EDGES_US.size)
    }
}

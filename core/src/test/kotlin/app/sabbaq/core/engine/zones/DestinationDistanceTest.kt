package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.ConditionFlags
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.ParsedRide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * «أقصى بُعد للوجهة» (2026-12-04: a driver was taken 40 km north and came back empty). A destination found farther than
 * the limit is refused before the tap; a tempting fare takes it anyway; an unknown place never refuses (rule 1.5).
 */
class DestinationDistanceTest {
    // The driver at 24.75,46.70; the tower about 5 km away, the far place about 39 km north.
    private val cache = PoiIndex.parse("""{"برج المملكه":{"lat":24.711,"lng":46.674},"حي الفروسيه":{"lat":25.10,"lng":46.70}}""")!!
    private val env = object : ZoneEnvironment {
        override fun driverLocation() = doubleArrayOf(24.75, 46.70)
        override fun poiIndex() = cache
        override fun requestGeocode(text: String) {}
        override fun nowMs() = 1_000_000L
    }
    private val on = EngineConfig(priceEnabled = false, timeEnabled = false, destMaxKmEnabled = true, destMaxKm = 15.0)

    private fun ride(dest: String, price: Double = 20.0) = ParsedRide(price = price, minutes = 4, destination = dest, addressAmbiguous = false)
    private fun reason(r: ParsedRide, c: EngineConfig) = ZoneEngine(env).evaluate(r, c, true, null).rejectReason

    @Test fun a_destination_beyond_the_limit_is_refused_a_near_one_is_not() {
        assertEquals("dest_too_far", reason(ride("حي الفروسيه"), on))
        assertNull(reason(ride("برج المملكه"), on))
    }

    @Test fun a_tempting_fare_takes_it_however_far() {
        val withException = on.copy(destMaxKmFareOverride = 30.0)
        assertNull("fare 35 ≥ 30", reason(ride("حي الفروسيه", price = 35.0), withException))
        assertEquals("fare 20 < 30", "dest_too_far", reason(ride("حي الفروسيه", price = 20.0), withException))
    }

    @Test fun an_unknown_place_or_an_unread_destination_never_refuses() {
        assertNull(reason(ride("مكان لا يعرفه احد تماما"), on))
        assertNull(reason(ParsedRide(price = 20.0, minutes = 4, destination = null, addressAmbiguous = true), on))
    }

    @Test fun off_or_without_a_limit_it_checks_nothing() {
        assertNull(reason(ride("حي الفروسيه"), on.copy(destMaxKmEnabled = false)))
        assertNull(reason(ride("حي الفروسيه"), on.copy(destMaxKm = 0.0)))
    }

    /** The driver writes road km: 10 km of straight line in Jeddah is 16 km of road (owner: by the road, not a line). */
    @Test fun the_limit_is_road_km_by_the_city() {
        val roads = object : ZoneEnvironment by env { override fun roadFactor() = RoadCircuity.of("jeddah") }
        // The tower is about 4.9 km away in a straight line: about 7.9 km of Jeddah's road.
        val near = ride("برج المملكه")
        assertNull(ZoneEngine(env).evaluate(near, on.copy(destMaxKm = 6.0), true, null).rejectReason)
        assertEquals("dest_too_far", ZoneEngine(roads).evaluate(near, on.copy(destMaxKm = 6.0), true, null).rejectReason)
        assertNull(ZoneEngine(roads).evaluate(near, on.copy(destMaxKm = 9.0), true, null).rejectReason)
        assertEquals(RoadCircuity.DEFAULT, RoadCircuity.of("unknown_city"), 0.0)
        assertEquals(RoadCircuity.DEFAULT, RoadCircuity.of(null), 0.0)
    }

    @Test fun the_administration_sees_it_among_the_flags() {
        val flags = ConditionFlags.of(on)
        assertTrue(flags, flags.endsWith("1"))
        assertTrue("telemetry detail rules", Regex("^[a-z0-9_.:=,-]{1,96}$").matches(flags))
    }
}

package app.sabbaq.core.engine.zones

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Jeeny writes a destination as Google spells it («Abdul Rahman Ibn Awf Rd»); the city file on the phone has
 * «Abdul Rahman Bin Owf St». The old lookup found nothing, the place stayed unknown and «reject when unknown» turned
 * the offer down (283 offers in 14 days, 2026-11-13). Names taken from the Riyadh and Jeddah city files.
 */
class LatinSkeletonTest {
    private val index = PoiIndex.parse("""{
        "abdul rahman bin owf st":{"lat":24.7700,"lng":46.7600},
        "ali bin al naqeeb":{"lat":24.6900,"lng":46.7200},
        "eastern ring road":{"lat":24.7300,"lng":46.7900},
        "western ring road":{"lat":24.6800,"lng":46.5700},
        "عبدالرحمن بن عوف":{"lat":24.7701,"lng":46.7601}
    }""")!!

    @Test fun the_same_street_spelt_another_way_is_found() {
        val awf = index.resolve("abdul rahman ibn awf rd", 24.75, 46.74, 30.0)
        assertNotNull(awf.point)
        assertEquals(24.77, awf.point!![0], 0.001)
        assertEquals("exact", awf.matchType)
        assertNotNull(index.resolve("ali ibn al naqib 4119", 24.75, 46.74, 30.0).point)
        assertEquals(24.73, index.resolve("eastern ring branch rd", 24.75, 46.74, 30.0).point!![0], 0.001)
    }

    @Test fun different_streets_stay_apart() {
        assertEquals(PoiIndex.latinSkeleton("Eastern Ring Road"), PoiIndex.latinSkeleton("eastern ring branch rd"))
        org.junit.Assert.assertNotEquals("Eastern and Western Ring are two roads",
            PoiIndex.latinSkeleton("Eastern Ring Road"), PoiIndex.latinSkeleton("Western Ring Road"))
        assertNull("Arabic is matched as Arabic", PoiIndex.latinSkeleton("عبدالرحمن بن عوف"))
        assertNull("too short to be a name", PoiIndex.latinSkeleton("Al Rd 12"))
    }
}

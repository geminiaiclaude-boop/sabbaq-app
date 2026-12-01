package app.sabbaq.fleet

import app.sabbaq.core.engine.EngineConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Audit report 33-13: a code carries the conditions only, never the home, tap points or zones unless asked, and is checked. */
class ProfileShareCodecTest {
    private val mine = EngineConfig(priceEnabled = true, minPrice = 15.0, smartDestLat = 24.7, smartDestLng = 46.6, clickX = 500, clickY = 1800,
        destZonesJson = "[{\"points\":[[1,1],[1,2],[2,2]]}]")

    @Test fun privacy_invariant() {
        val code = ProfileShareCodec.encode(mine, withZones = false)
        val o = ProfileShareCodec.decode(code)!!
        for (k in listOf("smartDestLat", "smartDestLng", "clickX", "clickY", "destZonesJson", "turboPoints")) assertFalse(k, o.containsKey(k))
        val applied = ProfileShareCodec.applyTo(EngineConfig(), o, withZones = true)
        assertEquals(15.0, applied.minPrice, 1e-9)
        assertEquals(0.0, applied.smartDestLat, 1e-9)
        assertNull(applied.clickX)
    }

    @Test fun a_changed_or_huge_code_is_refused() {
        val code = ProfileShareCodec.encode(mine, withZones = true)
        assertNotNull(ProfileShareCodec.decode(code))
        val tampered = code.replaceRange(5, 6, if (code[5] == 'a') "b" else "a")
        assertNull(ProfileShareCodec.decode(tampered))
        assertNull(ProfileShareCodec.decode("SBQ1-00000000-" + "A".repeat(70_000)))
        assertNull(ProfileShareCodec.decode("hello"))
    }
}

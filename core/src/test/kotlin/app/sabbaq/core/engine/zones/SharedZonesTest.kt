package app.sabbaq.core.engine.zones

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedZonesTest {
    private val square = "[[24.6,46.6],[24.6,46.7],[24.7,46.7]]"
    private val zones = """[
        {"name":"مطار الملك خالد","city":"riyadh","category":"airport","points":$square},
        {"name":"مطار الملك عبدالعزيز","city":"jeddah","category":"airport","points":$square},
        {"name":"منطقة عامة","points":$square},
        {"name":"مستشفى","city":"riyadh","category":"clinic","points":$square}
    ]"""

    private fun names(j: String) = Json.parseToJsonElement(j).jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }

    @Test fun a_driver_gets_their_city_and_the_country_wide_zones() {
        assertEquals(listOf("مطار الملك خالد", "منطقة عامة", "مستشفى"), names(SharedZones.forCity(zones, "riyadh")))
        assertEquals(listOf("مطار الملك عبدالعزيز", "منطقة عامة"), names(SharedZones.forCity(zones, "jeddah")))
    }

    @Test fun with_the_city_unknown_the_engine_keeps_every_zone_but_the_page_lists_none() {
        assertEquals(zones, SharedZones.forCity(zones, null))
        assertTrue(SharedZones.listedFor(zones, null).isEmpty())
        assertEquals(3, SharedZones.listedFor(zones, "riyadh").size)
    }

    @Test fun a_zone_the_driver_switched_off_is_left_out() {
        val off = SharedZones.writeOff(setOf(SharedZones.key("riyadh", "مطار الملك خالد")))
        assertEquals(listOf("منطقة عامة", "مستشفى"), names(SharedZones.withoutOff(SharedZones.forCity(zones, "riyadh"), off)))
        assertEquals("nothing off: the same text", zones, SharedZones.withoutOff(zones, "[]"))
        assertEquals(setOf("riyadh|مطار الملك خالد"), SharedZones.parseOff(off))
    }

    @Test fun an_unknown_category_is_listed_under_other() {
        val list = SharedZones.listedFor(zones, "riyadh")
        assertEquals(listOf("airport", "other", "other"), list.map { SharedZones.categoryOf(it) })
    }

    /** Every ready place is off until the driver turns it on (owner, 2026-11-11). */
    @Test fun only_the_places_switched_on_apply() {
        val zones = """[{"name":"مطار الملك خالد","city":"riyadh","points":[[1,1],[1,2],[2,2]]},{"name":"سفارة","city":"riyadh","points":[[1,1],[1,2],[2,2]]}]"""
        assertEquals("nothing on by default", "[]", SharedZones.onlyOn(zones, "[]"))
        val on = SharedZones.writeOff(setOf(SharedZones.key("riyadh", "سفارة")))
        assertEquals(listOf("سفارة"), names(SharedZones.onlyOn(zones, on)))
    }
    @Test fun the_administrations_tabs_come_between_the_built_in_ones_and_other() {
        val custom = SharedZones.customCategories(
            """[{"id":"malls","ar":"المولات","en":"Malls"},{"id":"airport","ar":"x","en":"x"},{"id":"Bad","ar":"x","en":"x"},""" +
                """{"id":"malls","ar":"y","en":"y"},{"id":"ports","ar":"","en":"Ports"},{"id":"parks","ar":"الحدائق","en":"Parks"}]""")
        assertEquals(listOf("malls", "parks"), custom.map { it.id })
        assertEquals("المولات", custom.first().ar)
        val order = SharedZones.order(custom)
        assertEquals(listOf("airport", "hospital", "embassy", "government", "malls", "parks", "other"), order)
        assertEquals("malls", SharedZones.categoryOf("malls", order))
        assertEquals("a tab the phone does not know is «other»", "other", SharedZones.categoryOf("stadiums", order))
        assertEquals("other", SharedZones.categoryOf("", order))
        // The writing is the administration's (AdminZones.writeCategories, its own round-trip test).
        assertEquals(emptyList<SharedZones.Category>(), SharedZones.customCategories("not json"))
    }
}

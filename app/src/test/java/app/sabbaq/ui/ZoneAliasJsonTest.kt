package app.sabbaq.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import app.sabbaq.ui.map.GeoPoint

class ZoneAliasJsonTest {
    private val points = listOf(GeoPoint(1.0, 1.0), GeoPoint(1.0, 2.0), GeoPoint(2.0, 2.0))

    @Test fun aliases_survive_saving_and_reading() {
        val text = ZoneJson.write(listOf(EditableZone("أ", true, points, aliases = listOf("UJ", "الجامعة"))))
        assertEquals(listOf("UJ", "الجامعة"), ZoneJson.parse(text).single().aliases)
    }

    @Test fun a_zone_without_aliases_stays_as_it_was() {
        val text = ZoneJson.write(listOf(EditableZone("أ", true, points)))
        assertFalse("aliases" in text)
        assertEquals(emptyList<String>(), ZoneJson.parse(text).single().aliases)
    }
}

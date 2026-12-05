package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 20 H-03: a zone list is checked and its change summed up before it reaches a country's drivers. */
class AdminZoneGeometryTest {
    private fun zone(name: String, vararg p: Pair<Double, Double>, city: String = "riyadh", id: String? = null) =
        """{"name":"$name","city":"$city"${id?.let { ",\"id\":\"$it\"" } ?: ""},"points":[${p.joinToString(",") { "[${it.first},${it.second}]" }}]}"""
    private val square = arrayOf(24.70 to 46.60, 24.70 to 46.62, 24.72 to 46.62, 24.72 to 46.60)

    @Test fun a_sound_zone_passes() {
        val c = AdminZoneGeometry.check("[${zone("Olaya", *square)}]", "SA", ar = false)
        assertTrue(c.errors.isEmpty() && c.warnings.isEmpty())
    }

    @Test fun crossed_empty_outside_and_swapped_are_refused() {
        val bowtie = zone("Bow", 24.70 to 46.60, 24.72 to 46.62, 24.70 to 46.62, 24.72 to 46.60)
        val flat = zone("Flat", 24.70 to 46.60, 24.71 to 46.61, 24.72 to 46.62)
        val outside = zone("Cairo", 30.04 to 31.23, 30.05 to 31.24, 30.06 to 31.23)
        val swapped = zone("Swapped", 46.60 to 24.70, 46.62 to 24.70, 46.62 to 24.72)
        for (z in listOf(bowtie, flat, outside, swapped)) assertEquals(z, 1, AdminZoneGeometry.check("[$z]", "SA", ar = false).errors.size)
        assertTrue(AdminZoneGeometry.check("[$swapped]", "SA", ar = false).errors.single().contains("swapped"))
    }

    @Test fun large_and_repeated_are_said_not_refused() {
        val city = zone("Whole city", 24.4 to 46.4, 24.4 to 46.9, 24.9 to 46.9, 24.9 to 46.4)
        val c = AdminZoneGeometry.check("[$city,${zone("Olaya", *square)},${zone("olaya", *square)}]", "SA", ar = false)
        assertTrue(c.errors.isEmpty())
        assertEquals(2, c.warnings.size)
        assertTrue(AdminZoneGeometry.areaKm2(listOf(24.4 to 46.4, 24.4 to 46.9, 24.9 to 46.9, 24.9 to 46.4)) > AdminZoneGeometry.LARGE_KM2)
    }

    @Test fun the_change_is_counted_by_lasting_id() {
        val base = "[${zone("A", *square, id = "aaaaaa1")},${zone("B", *square, id = "bbbbbb1")}]"
        val next = "[${zone("A renamed", *square, id = "aaaaaa1")},${zone("C", *square, id = "cccccc1")}]"
        assertEquals(AdminZoneGeometry.Diff(added = 1, changed = 1, removed = 1), AdminZoneGeometry.diff(base, next))
    }
}

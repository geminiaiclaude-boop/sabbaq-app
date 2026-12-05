package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The web panel was removed (2026-11-02): editing a country's zones as text moved into the app's
 * administration with the server's own rules (private.zones_ok, 0022), and the ready Saudi list
 * ships with the app.
 */
class AdminZoneTextTest {
    private val tri = "[[24.6,46.6],[24.6,46.7],[24.7,46.7]]"

    @Test fun the_rules_are_the_servers() {
        assertNull(AdminZoneText.problem("[]", true))
        assertNull(AdminZoneText.problem("", true))
        assertNull(AdminZoneText.problem("""[{"name":"مطار","city":"riyadh","category":"airport","active":true,"points":$tri},{"name":"كل الدولة","points":$tri}]""", true))
        assertNotNull("not JSON", AdminZoneText.problem("{", true))
        assertNotNull("not a list", AdminZoneText.problem("{}", true))
        assertNotNull("no name", AdminZoneText.problem("""[{"points":$tri}]""", true))
        assertNotNull("name over 60", AdminZoneText.problem("""[{"name":"${"a".repeat(61)}","points":$tri}]""", true))
        assertNotNull("active as text", AdminZoneText.problem("""[{"name":"A","active":"yes","points":$tri}]""", true))
        assertNotNull("city with capitals", AdminZoneText.problem("""[{"name":"A","city":"Riyadh","points":$tri}]""", true))
        assertNotNull("empty city", AdminZoneText.problem("""[{"name":"A","city":"","points":$tri}]""", true))
        assertNotNull("unknown category", AdminZoneText.problem("""[{"name":"A","category":"mall","points":$tri}]""", true))
        assertNotNull("two points", AdminZoneText.problem("""[{"name":"A","points":[[24.6,46.6],[24.6,46.7]]}]""", true))
        assertNotNull("latitude out of range", AdminZoneText.problem("""[{"name":"A","points":[[95,46.6],[24.6,46.7],[24.7,46.7]]}]""", true))
        assertNotNull("point as text", AdminZoneText.problem("""[{"name":"A","points":[["24.6","46.6"],[24.6,46.7],[24.7,46.7]]}]""", true))
        val many = (1..501).joinToString(",", "[", "]") { """{"name":"Z$it","points":$tri}""" }
        assertNotNull("501 zones", AdminZoneText.problem(many, true))
        assertEquals("the reason names the zone", true, AdminZoneText.problem("""[{"name":"A","points":$tri},{"name":"B","category":"mall","points":$tri}]""", true)!!.contains("2"))
    }

    @Test fun the_ready_list_ships_unchanged_and_passes_the_rules() {
        val shipped = File("src/main/assets/zones/default_zones_sa.json").readText()
        assertEquals("the app carries docs/default-zones-sa.json as it is", File("../docs/default-zones-sa.json").readText(), shipped)
        assertNull(AdminZoneText.problem(shipped, true))
        assertTrue(shipped.contains("\"category\": \"airport\"") || shipped.contains("\"category\":\"airport\""))
    }

    /** The owner (2026-11-03): the ready list is live with the new app, seeded by migration 0028 from the same file. */
    // 0072 (owner, 2026-11-11) adds the airports, embassies and checkpoints the file gained after 0028's sixteen. The two
    // seeds together are the file, in order, so the server and the admin panel's «إضافة القائمة الجاهزة» never drift apart.
    @Test fun the_server_seeds_the_same_ready_list() {
        fun seed(name: String) = File("../supabase/migrations/$name").readText().substringAfter("\$z\$").substringBefore("\$z\$")
        // 0147 (audit 29 M-07) corrects the seeded list on the server: these places country-wide, the second consulate
        // gone. The file is the seeds with the same corrections, and the migration names each of them.
        val fix = File("../supabase/migrations/0147_audit_report29.sql").readText()
        val seeded = (Json.parseToJsonElement(seed("0028_default_zones_sa.sql")) as JsonArray) + (Json.parseToJsonElement(seed("0072_more_default_zones_sa.sql")) as JsonArray)
        val corrected = JsonArray(seeded.mapNotNull { e ->
            val o = e as JsonObject
            val name = (o["name"] as JsonPrimitive).content
            when {
                name in DROPPED -> null
                name in COUNTRY_WIDE -> JsonObject(o - "city")
                else -> o
            }
        })
        // Each place carries a fixed id since Gemini 279 #240 (sha1 of country, city and name; the seeds have none).
        val docs = Json.parseToJsonElement(File("../docs/default-zones-sa.json").readText()) as JsonArray
        val ids = docs.map { ((it as JsonObject)["id"] as JsonPrimitive).content }
        assertTrue("every place has its own 16-character id", ids.all { Regex("^[0-9a-f]{16}$").matches(it) } && ids.toSet().size == ids.size)
        assertEquals(JsonArray(docs.map { JsonObject((it as JsonObject) - "id") }), corrected)
        (DROPPED + COUNTRY_WIDE).forEach { assertTrue("0147 corrects «$it»", "'$it'" in fix) }
    }

    private companion object {
        val DROPPED = setOf("القنصلية العامة للولايات المتحدة في الظهران")
        val COUNTRY_WIDE = setOf("مطار الملك سلمان المحلي", "مطار العلا الدولي", "مطار وادي الدواسر", "مطار طريف", "مطار خليج نيوم", "مطار بيشة المحلي", "مطار الوجه المحلي", "مطار القريات", "مطار البحر الأحمر", "مطار رفحاء", "مطار شرورة المحلي", "مركز تفتيش عيبان", "نقطة تفتيش ام الجماجم", "تفتيش محافظة المجاردة", "تفتيش محافظة العرضيات")
    }
}

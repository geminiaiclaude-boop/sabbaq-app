package app.sabbaq.core.engine

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The server's check of a draft (private.engine_policy_spec, 0031) and the phone's
 * [EnginePolicy.parse] allow exactly the same lists, kinds, bounds and switches: a draft the
 * server accepts is never refused by every phone, and the other way round.
 */
class EnginePolicyServerContractTest {
    private val spec: JsonObject by lazy {
        val migrations = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "supabase/migrations") }.first { it.isDirectory }
        val sql = migrations.listFiles()!!.filter { it.name.endsWith(".sql") }.sortedBy { it.name }
            .last { "private.engine_policy_spec()" in it.readText() && "select '{" in it.readText() }.readText()
        val text = sql.substringAfter("private.engine_policy_spec()").substringAfter("select '").substringBefore("'::jsonb")
        Json.parseToJsonElement(text) as JsonObject
    }

    @Test fun same_lists_and_kinds() {
        val server = (spec["lists"] as JsonObject).mapValues { (it.value as JsonPrimitive).content }
        val phone = EnginePolicy.LISTS.mapValues { it.value.kind.name.lowercase() }
        assertEquals(phone, server)
    }

    @Test fun same_timing_bounds() {
        val server = (spec["timing"] as JsonObject).mapValues { (k, v) -> (v as JsonArray).let { it[0].let { a -> (a as JsonPrimitive).long }..(it[1] as JsonPrimitive).long } }
        assertEquals(EnginePolicy.TIMING_BOUNDS, server)
        val reread = (spec["reread"] as JsonArray).map { (it as JsonPrimitive).long }
        assertEquals(listOf(EnginePolicy.REREAD_BOUNDS.first, EnginePolicy.REREAD_BOUNDS.last, EnginePolicy.MAX_REREADS.toLong()), reread)
    }

    @Test fun same_switches_and_limits() {
        assertEquals(EnginePolicy.SWITCHES, (spec["switches"] as JsonArray).map { (it as JsonPrimitive).content })
        assertEquals(EnginePolicy.MAX_ENTRIES.toLong(), (spec["max_entries"] as JsonPrimitive).long)
        assertEquals(EnginePolicy.MAX_WORD.toLong(), (spec["max_word"] as JsonPrimitive).long)
    }

    @Test fun same_tap_bounds_and_profile_envelope() {
        val tap = spec["tap"] as JsonObject
        val climb = (tap["climb_hops"] as JsonArray).map { (it as JsonPrimitive).long.toInt() }
        assertEquals(listOf(TapRules.CLIMB.first, TapRules.CLIMB.last), climb)
        val share = (tap["max_target_share"] as JsonArray).map { (it as JsonPrimitive).content.toDouble() }
        assertEquals(listOf(TapRules.SHARE.start, TapRules.SHARE.endInclusive), share)
        assertEquals(TapRules.METHODS, (tap["methods"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(EnginePolicy.TAP_KEYS, tap.keys)
        val profiles = spec["profiles"] as JsonObject
        assertEquals(ScreenProfile.KEYS, (profiles["keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(ScreenProfile.MAX_PROFILES.toLong(), (profiles["max"] as JsonPrimitive).long)
        assertEquals(ScreenProfile.MAX_SELECTORS.toLong(), (profiles["max_selectors"] as JsonPrimitive).long)
        assertEquals(EnginePolicy.SCHEMA5_KEYS, (spec["schema5_keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        val zones = spec["zones"] as JsonObject
        assertEquals(EnginePolicy.ZONE_KEYS, zones.keys)
        fun range(k: String) = (zones[k] as JsonArray).map { (it as JsonPrimitive).content.toDouble() }
        assertEquals(listOf(EnginePolicy.ZONE_RADIUS.start, EnginePolicy.ZONE_RADIUS.endInclusive), range("unknown_exclude_radius_km"))
        assertEquals(listOf(EnginePolicy.ZONE_REGION.start, EnginePolicy.ZONE_REGION.endInclusive), range("region_deg"))
        assertEquals(listOf(EnginePolicy.ZONE_TTL.first.toDouble(), EnginePolicy.ZONE_TTL.last.toDouble()), range("verdict_ttl_ms"))
        assertEquals(listOf(EnginePolicy.ZONE_CORRIDOR.first.toDouble(), EnginePolicy.ZONE_CORRIDOR.last.toDouble()), range("corridor_every_ms"))
        assertEquals(EnginePolicy.ZoneRules.GEOCODERS, (zones["geocode_order"] as JsonArray).map { (it as JsonPrimitive).content })
    }

    @Test fun same_package_guard() {
        val vendors = (spec["package_vendors"] as JsonObject).mapValues { (_, v) -> (v as JsonArray).map { (it as JsonPrimitive).content } }
        assertEquals(EnginePolicy.PACKAGE_VENDORS, vendors)
        assertEquals(EnginePolicy.PACKAGE_DENIED, (spec["package_denied"] as JsonArray).map { (it as JsonPrimitive).content })
        assertEquals(EnginePolicy.LISTS.filterValues { it.kind == EnginePolicy.Kind.PACKAGE }.keys, EnginePolicy.PACKAGE_VENDORS.keys)
    }

    @Test fun same_decision_rules() {
        assertEquals(EnginePolicy.SCHEMA6_KEYS, (spec["schema6_keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        val d = spec["decision"] as JsonObject
        assertEquals(listOf(EnginePolicy.DESTINATION_HOLD.first, EnginePolicy.DESTINATION_HOLD.last),
            (d["destination_hold_ms"] as JsonArray).map { (it as JsonPrimitive).long })
        val flags = (d["flags"] as JsonArray).map { (it as JsonPrimitive).content }
        assertEquals(EnginePolicy.DecisionRules.FLAGS.keys.toList(), flags)
        assertEquals(EnginePolicy.DECISION_KEYS, setOf("destination_hold_ms", "place_terms", "max_holds", "clock_tamper_hours", "zone_hold_ms", "zone_holds") + flags)
        assertEquals(listOf(EnginePolicy.ZONE_HOLD.first, EnginePolicy.ZONE_HOLD.last), (d["zone_hold_ms"] as JsonArray).map { (it as JsonPrimitive).long })
        assertEquals(listOf(EnginePolicy.ZONE_HOLDS_RANGE.first.toLong(), EnginePolicy.ZONE_HOLDS_RANGE.last.toLong()), (d["zone_holds"] as JsonArray).map { (it as JsonPrimitive).long })
        val terms = d["place_terms"] as JsonObject
        assertEquals(EnginePolicy.MAX_PLACE_GROUPS.toLong(), (terms["max_groups"] as JsonPrimitive).long)
        assertEquals(listOf(EnginePolicy.PLACE_GROUP_SIZE.first.toLong(), EnginePolicy.PLACE_GROUP_SIZE.last.toLong()),
            (terms["group"] as JsonArray).map { (it as JsonPrimitive).long })
        assertEquals(listOf(2L, EnginePolicy.MAX_WORD.toLong()), (terms["word"] as JsonArray).map { (it as JsonPrimitive).long })
        assertEquals(listOf(EnginePolicy.MAX_HOLDS.first.toLong(), EnginePolicy.MAX_HOLDS.last.toLong()), (d["max_holds"] as JsonArray).map { (it as JsonPrimitive).long })
        assertEquals(listOf(EnginePolicy.CLOCK_TAMPER_HOURS.first.toLong(), EnginePolicy.CLOCK_TAMPER_HOURS.last.toLong()),
            (d["clock_tamper_hours"] as JsonArray).map { (it as JsonPrimitive).long })
    }

    @Test fun same_schema_and_reading_bounds() {
        assertEquals(EnginePolicy.SCHEMA.toLong(), (spec["schema"] as JsonPrimitive).long)
        assertEquals(EnginePolicy.SCHEMA2_LISTS.toSet(), (spec["schema2_lists"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(EnginePolicy.SCHEMA4_KEYS, (spec["schema4_keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(EnginePolicy.SCHEMA7_KEYS, (spec["schema7_keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(EnginePolicy.SCHEMA8_KEYS, (spec["schema8_keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(EnginePolicy.SCHEMA9_KEYS, (spec["schema9_keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(EnginePolicy.SCHEMA11_KEYS, (spec["schema11_keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(EnginePolicy.SCHEMA12_KEYS, (spec["schema12_keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(EnginePolicy.SCHEMA14_KEYS, (spec["schema14_keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(EnginePolicy.SCHEMA15_KEYS, (spec["schema15_keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(EnginePolicy.SCHEMA17_KEYS, (spec["schema17_keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(RootTap.WRITES, ((spec["tap"] as JsonObject)["root_write"] as JsonArray).map { (it as JsonPrimitive).content })
        val reading = spec["reading"] as JsonObject
        assertEquals(EnginePolicy.MAX_FIXED_MINUTES.toLong(), (reading["max_fixed_minutes"] as JsonPrimitive).long)
        assertEquals(EnginePolicy.MAX_PHRASES.toLong(), (reading["max_phrases"] as JsonPrimitive).long)
        assertEquals(EnginePolicy.MAX_PHRASE_MINUTES.toLong(), (reading["max_phrase_minutes"] as JsonPrimitive).long)
    }
}

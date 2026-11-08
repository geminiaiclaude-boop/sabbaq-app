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
        val phone = EnginePolicy.LISTS.mapValues { if (it.value.kind == EnginePolicy.Kind.ID) "id" else "word" }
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

    @Test fun same_schema_and_reading_bounds() {
        assertEquals(EnginePolicy.SCHEMA.toLong(), (spec["schema"] as JsonPrimitive).long)
        assertEquals(EnginePolicy.SCHEMA2_LISTS.toSet(), (spec["schema2_lists"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        assertEquals(EnginePolicy.SCHEMA4_KEYS, (spec["schema4_keys"] as JsonArray).map { (it as JsonPrimitive).content }.toSet())
        val reading = spec["reading"] as JsonObject
        assertEquals(EnginePolicy.MAX_FIXED_MINUTES.toLong(), (reading["max_fixed_minutes"] as JsonPrimitive).long)
        assertEquals(EnginePolicy.MAX_PHRASES.toLong(), (reading["max_phrases"] as JsonPrimitive).long)
        assertEquals(EnginePolicy.MAX_PHRASE_MINUTES.toLong(), (reading["max_phrase_minutes"] as JsonPrimitive).long)
    }
}

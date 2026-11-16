package app.sabbaq.admin

import app.sabbaq.core.engine.EnginePolicy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A draft carries the schema its parts need: the tap cap (schema 7) was sent as schema 6 and the server refused it
 * («schema_needs_7»), so the administration could not set it at all (2026-11-13). Schema 8 and 9 parts likewise.
 */
class EngineDraftSchemaTest {
    private fun schemaOf(d: EngineDraft) = (d.body()["schema"] as JsonPrimitive).int
    private fun parses(d: EngineDraft) = EnginePolicy.parse(buildJsonObject { put("version", 3); put("body", d.body()) }).isSuccess

    @Test fun the_tap_cap_is_sent_as_schema_7() {
        val d = EngineDraft(timing = mapOf("semantic_cap_ms" to "90"))
        assertEquals(7, schemaOf(d))
        assertTrue(parses(d))
    }

    @Test fun the_place_wait_and_the_rules_are_sent_as_schema_8() {
        val d = EngineDraft(zoneHold = "300", decisionFlags = mapOf("unread_price_passes" to false))
        assertEquals(8, schemaOf(d))
        assertTrue(parses(d))
        assertEquals(8, schemaOf(EngineDraft(adds = mapOf("zones.son_words" to "bint"))))
    }

    @Test fun turbo_condition_rule_is_sent_as_schema_9() {
        val d = EngineDraft(decisionFlags = mapOf("turbo_waits_for_every_condition" to false))
        assertEquals(9, schemaOf(d))
        assertTrue(parses(d))
    }
}

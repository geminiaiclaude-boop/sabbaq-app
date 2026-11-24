package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review admin #18/#19: «start from the active one» kept only what the editor has fields for, so a policy carrying the
 * schema-10 engine package ("code") or a newer decision rule lost it; and the draft lived in plain `remember`.
 */
class EngineDraftPassthroughTest {
    private val withCode = Json.parseToJsonElement("""
        {"schema":12,
         "lists":{"jeeny.accept":{"add":["خذها"]}},
         "timing":{"same_ride_cooldown_ms":3000},
         "switches":{"turbo":false},
         "decision":{"destination_hold_ms":300,"retake_after_ms":900,"retakes":1},
         "code":{"version":7,"url":"https://example.org/engine-7.js","sha256":"${"a".repeat(64)}","sig":"QUJD","bridge":2,"mode":"shadow"}}
    """.trimIndent()) as JsonObject

    /** Every key and value of [inner] is in [outer] (objects compared key by key). */
    private fun assertContains(path: String, inner: JsonElement, outer: JsonElement?) {
        if (inner is JsonObject) {
            assertTrue("$path is an object", outer is JsonObject)
            for ((k, v) in inner) if (k != "schema") assertContains("$path.$k", v, (outer as JsonObject)[k])
        } else assertEquals(path, inner, outer)
    }

    @Test fun start_from_the_active_one_keeps_what_the_editor_has_no_field_for() {
        val back = EngineDraft.of(withCode).body()
        assertContains("body", withCode, back)
        assertEquals("the engine package keeps schema 10 or more", 12, (back["schema"] as JsonPrimitive).intOrNull)
    }

    @Test fun an_edit_still_wins_over_the_kept_value() {
        val edited = EngineDraft.of(withCode).copy(destinationHold = "450").body()
        assertEquals("450", ((edited["decision"] as JsonObject)["destination_hold_ms"] as JsonPrimitive).content)
        assertEquals("900", ((edited["decision"] as JsonObject)["retake_after_ms"] as JsonPrimitive).content)
    }

    @Test fun a_draft_built_here_has_nothing_kept_and_round_trips() {
        val d = EngineDraft(adds = mapOf("bolt.accept_ids" to "takeButton"), timing = mapOf("same_ride_cooldown_ms" to "3000"))
        assertTrue(EngineDraft.passthroughOf(d.body()).isEmpty())
        assertEquals(d.body(), EngineDraft.of(d.body()).body())
    }

    @Test fun the_draft_survives_saved_state() {
        val d = EngineDraft.of(withCode).copy(note = "fix the minutes", phrases = "أقل من دقيقة = 1")
        assertEquals(d, EngineDraft.decode(EngineDraft.encode(d)))
        assertNull("unreadable saved text restores nothing, no crash", EngineDraft.decode("{not json"))
    }
}

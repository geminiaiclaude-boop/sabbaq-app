package app.sabbaq.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Schema 7 (owner, 2026-11-12: Jeeny does not wait): how long the accept click may hold is remote, within bounds. */
class EnginePolicyTapCapTest {
    private fun parse(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":9,"body":$body}""") as JsonObject)
    private fun errors(body: String) = (parse(body).exceptionOrNull() as? EnginePolicy.Invalid)?.errors.orEmpty()

    @Test fun no_value_is_the_built_in_cap() {
        assertEquals(TapLadder.SEMANTIC_CAP_MS, EnginePolicy.DEFAULT.timing.semanticCapMs)
        assertEquals(TapLadder.SEMANTIC_CAP_MS, EnginePolicy.DEFAULT.timing.value("semantic_cap_ms"))
    }

    @Test fun a_schema_7_policy_sets_the_cap() {
        assertEquals(90L, parse("""{"schema":7,"timing":{"semantic_cap_ms":90}}""").getOrThrow().timing.semanticCapMs)
    }

    @Test fun the_cap_needs_schema_7_and_stays_in_bounds() {
        assertTrue("schema_needs_7" in errors("""{"schema":6,"timing":{"semantic_cap_ms":90}}"""))
        assertTrue("timing:semantic_cap_ms" in errors("""{"schema":7,"timing":{"semantic_cap_ms":20}}"""))
        assertTrue("timing:semantic_cap_ms" in errors("""{"schema":7,"timing":{"semantic_cap_ms":5000}}"""))
    }

    @Test fun this_build_reads_schema_7() {
        assertTrue(EnginePolicy.SCHEMA >= 7)
        assertTrue(EnginePolicy.SCHEMA7_KEYS.all { it in EnginePolicy.TIMING_BOUNDS })
    }
}

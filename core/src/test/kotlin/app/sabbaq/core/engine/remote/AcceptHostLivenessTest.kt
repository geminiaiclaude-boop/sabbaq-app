package app.sabbaq.core.engine.remote

import app.sabbaq.core.engine.EngineConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit A2-01: a frame read the phone never answers does not stop every frame after it. */
class AcceptHostLivenessTest {
    private var clock = 1_000_000L
    private val host = AcceptHost({ EngineConfig() }, { clock })

    private fun send(input: String): List<JsonObject> =
        (host.handle(Json.parseToJsonElement(input) as JsonObject)["cmds"] as JsonArray).map { it as JsonObject }

    private fun List<JsonObject>.reads() = count { (it["c"] as? JsonPrimitive)?.content == "read" }

    @Test fun the_phone_dropping_the_waits_lets_the_next_event_read() {
        assertTrue(send("""{"e":"event","t":1}""").reads() == 1)
        // The answer never came (the gate closed): events only mark the frame dirty.
        assertTrue(send("""{"e":"event","t":2}""").reads() == 0)
        send("""{"e":"reset"}""")
        assertTrue("after the phone's reset the next event reads", send("""{"e":"event","t":3}""").reads() == 1)
    }

    @Test fun a_read_lost_for_longer_than_any_wait_is_given_up() {
        assertTrue(send("""{"e":"event","t":1}""").reads() == 1)
        clock += 1_000
        assertTrue("within the lease the frame still waits", send("""{"e":"event","t":2}""").reads() == 0)
        clock += 10_000
        val after = send("""{"e":"event","t":3}""")
        assertTrue(after.toString(), after.reads() == 1)
        assertTrue(after.any { (it["reason"] as? JsonPrimitive)?.content == "host_frame_lease" })
    }
}

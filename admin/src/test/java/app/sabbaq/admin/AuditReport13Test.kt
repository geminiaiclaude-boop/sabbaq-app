package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 13 §8.1: the database's calls to the Edge functions in the server card. */
class AuditReport13Test {
    private fun health(functions: String) = ServerHealth.parse(Json.parseToJsonElement(
        """{"db_bytes":1,"push":{"waiting":0,"stuck":0,"sent_24h":5,"expired_24h":2}$functions}""") as JsonObject)

    @Test fun the_function_calls_are_read_and_judged() {
        val h = health(""","functions":{"available":true,"calls_24h":40,"errors_24h":4,"last_error":"http 401"}""")
        assertEquals(40L, h.functionCalls24h)
        assertEquals(4L, h.functionErrors24h)
        assertEquals(2L, h.pushExpired24h)
        assertEquals("http 401", h.functionLastError)
    }

    @Test fun a_server_before_0136_shows_no_function_row() {
        assertNull(health("").functionCalls24h)
        assertNull(health(""","functions":{"available":false}""").functionCalls24h)
    }

    @Test fun the_failed_audit_action_has_its_words() {
        assertTrue(AdminControl.actionLabel("pg_net_told") != "pg_net_told")
    }
}

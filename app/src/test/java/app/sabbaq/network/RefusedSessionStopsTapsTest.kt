package app.sabbaq.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The tap gate reads only the driver's switch and the saved subscription end (SnipingGate). A refresh token the
 * server refuses (the account was blocked, deleted or signed out) must therefore close both, wherever the refusal is
 * met: renewing a running session already did, while resuming after a process restart only wiped the saved session,
 * so a blocked driver's phone kept accepting offers until the old paid end date.
 */
class RefusedSessionStopsTapsTest {
    private val source = File("src/main/java/app/sabbaq/network/SupabaseClient.kt").readLines()

    @Test fun every_refused_refresh_token_closes_the_tap_gate() {
        val refusals = source.indices.filter { source[it].contains("is RefreshRefusedException") }
        assertEquals("the renewal and the resume after a restart", 2, refusals.size)
        refusals.forEach { at ->
            val branch = source.subList(at, minOf(at + 6, source.size)).joinToString("\n")
            assertTrue("line ${at + 1} must end the refused session", branch.contains("endRefusedSession()"))
        }
    }

    @Test fun the_refused_session_clears_the_saved_period_and_the_switch() {
        val start = source.indexOfFirst { it.contains("private fun endRefusedSession()") }
        assertTrue(start >= 0)
        val body = source.subList(start, start + 5).joinToString("\n")
        assertTrue(body.contains("SessionVault::clear"))
        assertTrue(body.contains("subscriptionEndsAtMs = 1L"))
        assertTrue(body.contains("stopMonitoring(\"session_refused\")"))
    }
}

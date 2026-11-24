package app.sabbaq.network

import app.sabbaq.ui.SessionRetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Owner, 2026-11-17: «الاحتفاظ بجلسة المستخدم ولا نطلب منه تسجيل دخول اذا دخل الا في الحالات الهندسية». Only the auth
 * server's own refusal (signed out elsewhere, blocked, deleted) or the driver's sign-out ends a saved session; a resume
 * that failed for the network tries again by itself.
 */
class SessionKeptTest {
    @Test fun a_failed_resume_tries_again_by_itself() {
        assertEquals(listOf(5_000L, 15_000L, 30_000L, 60_000L, 60_000L), (0..4).map(SessionRetry::delayMs))
        val main = File("src/main/java/app/sabbaq/ui/MainActivity.kt").readText()
        assertEquals("both failure paths retry", 2, Regex("""sessionRestoreUnavailable\(\); retryLater\(appContext\)""").findAll(main).count())
    }

    @Test fun only_the_auth_server_s_refusal_wipes_the_saved_session() {
        val client = File("src/main/java/app/sabbaq/network/SupabaseClient.kt").readText()
        assertTrue("isPermanentRefreshTokenRejection(response.code, response.body)" in client)
        // The saved session is wiped in four places only: a refusal, the driver signing out, a new sign-in, and the
        // account deleted on the server (audit A4-04). Every wipe goes through the vault writer, the one place that
        // calls SessionVault.clear.
        assertEquals("endRefusedSession, clearSession(forget) and the deleted account", 3, Regex("""vault\.clear\(\)""").findAll(client).count())
        assertTrue("the deleted account's vault goes", "if (sessions.clearIfMatches(token)) {\n                    refreshToken = null\n                    vault.clear()" in client.replace("\r\n", "\n"))
        assertEquals(1, Regex("""SessionVault::clear""").findAll(client).count())
        assertTrue("if (forget) vault.clear()" in client)
    }
}

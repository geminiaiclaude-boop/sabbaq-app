package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review admin #6: a refused administration call dropped the server's reason and showed the generic fallback. Every
 * code an `admin_*` function raises has words, and the admin call carries the code to the panel.
 */
class AdminErrorsTest {
    private val functionStart = Regex("""(?i)create\s+(?:or\s+replace\s+)?function\s+""")
    private val raised = Regex("""(?i)raise\s+exception\s+'([a-z][a-z0-9_]*)'""")

    private fun adminCodes(): Map<String, String> {
        val out = sortedMapOf<String, String>()
        File("../supabase/migrations").listFiles()!!.filter { it.name.endsWith(".sql") }.sortedBy { it.name }.forEach { f ->
            functionStart.split(f.readText()).drop(1).forEach { part ->
                val name = Regex("""^(?:public\.)?(\w+)""").find(part)?.groupValues?.get(1) ?: return@forEach
                if (!name.startsWith("admin_")) return@forEach
                // A code the same function catches by its message (0123's dry run) never reaches the panel.
                raised.findAll(part).map { it.groupValues[1] }.filterNot { Regex("""sqlerrm\s*(?:<>|=)\s*'$it'""").containsMatchIn(part) }
                    .forEach { out.putIfAbsent(it, "$name (${f.name})") }
            }
        }
        return out
    }

    @Test fun every_code_an_admin_function_raises_has_words() {
        val codes = adminCodes()
        assertTrue("the scan finds the known codes", "too_many_ids" in codes && "version_must_increase" in codes)
        val missing = codes.filterKeys { it !in AdminErrors.WORDS }
        assertEquals(emptyMap<String, String>(), missing)
        AdminErrors.WORDS.forEach { (code, words) ->
            assertTrue(code, words.first.isNotBlank() && words.second.isNotBlank() && words.first != words.second)
        }
    }

    @Test fun only_a_code_shaped_value_is_looked_up() {
        assertNotNull(AdminErrors.text("too_many_ids"))
        assertNull(AdminErrors.text("Too Many; drop table"))
        assertNull(AdminErrors.text(null))
        assertNull("a failure that is not an admin call carries no code", AdminErrors.codeOf(IllegalStateException("x:too_many_ids")))
        val named = app.sabbaq.network.SupabaseClient.FeatureException.fromStatus(400, "too_many_ids")
        assertEquals("too_many_ids", AdminErrors.codeOf(named))
        assertEquals("REJECTED:too_many_ids", named.message)
    }

    // 0114: banning an administrator is refused with errcode 42501 (HTTP 403); it must not lock the panel as a lost session.
    @Test fun an_administrator_refusal_is_not_a_lost_session() {
        assertEquals(app.sabbaq.network.SupabaseClient.FeatureFailure.REJECTED, app.sabbaq.network.SupabaseClient.FeatureException.fromStatus(403, "admin_account").kind)
        assertEquals(app.sabbaq.network.SupabaseClient.FeatureFailure.SESSION, app.sabbaq.network.SupabaseClient.FeatureException.fromStatus(403, "not_admin").kind)
        assertEquals(app.sabbaq.network.SupabaseClient.FeatureFailure.SESSION, app.sabbaq.network.SupabaseClient.FeatureException.fromStatus(403).kind)
        assertNotNull(AdminErrors.text("admin_account"))
    }

    /**
     * Every code the server refuses with 403 that has words here is a refusal of the request: a limited administrator
     * pressing a full administrator's button sees «full_admin_only» and the panel stays open (it locked as a lost session).
     */
    @Test fun a_named_403_refusal_never_locks_the_panel() {
        val raised403 = Regex("""raise\s+exception\s+'([a-z_]+)'\s+using\s+errcode\s*=\s*'42501'""")
        val codes = File("../supabase/migrations").listFiles()!!.filter { it.name.endsWith(".sql") }
            .flatMap { f -> raised403.findAll(f.readText()).map { it.groupValues[1] }.toList() }.toSet()
        assertTrue("the scan finds the codes", "full_admin_only" in codes && "not_admin" in codes)
        // These are a lost administrator session (or no driver at all), as fromStatus means them; never the request.
        val session = setOf("not_admin", "not_authenticated", "unauthorized", "unregistered", "not_eligible", "account_blocked",
            "unsupported_or_unverified_identity", "auth_user_missing")
        val worded = codes.filter { it in AdminErrors.WORDS && it !in session }
        val before = app.sabbaq.network.SupabaseClient.FeatureException.moreRequestRefusals
        try {
            app.sabbaq.network.SupabaseClient.FeatureException.moreRequestRefusals = AdminErrors.REQUEST_REFUSALS
            worded.forEach {
                assertEquals(it, app.sabbaq.network.SupabaseClient.FeatureFailure.REJECTED,
                    app.sabbaq.network.SupabaseClient.FeatureException.fromStatus(403, it).kind)
            }
            assertEquals(app.sabbaq.network.SupabaseClient.FeatureFailure.SESSION,
                app.sabbaq.network.SupabaseClient.FeatureException.fromStatus(403, "not_admin").kind)
        } finally {
            app.sabbaq.network.SupabaseClient.FeatureException.moreRequestRefusals = before
        }
        assertTrue("the app hands the set over", "moreRequestRefusals = AdminErrors.REQUEST_REFUSALS" in File("src/main/java/app/sabbaq/admin/AdminApp.kt").readText())
    }

    @Test fun the_admin_call_hands_the_servers_code_on() {
        val client = File("../client/src/main/java/app/sabbaq/network/SupabaseClient.kt").readText()
        val adminRpc = client.substring(client.indexOf("suspend fun rpcRaw("), client.indexOf("data class TablePage("))
        assertTrue("adminRpc names the server's code", "serverErrorDetail(response.body)" in adminRpc)
        val panel = File("src/main/java/app/sabbaq/ui/admin/AdminCommon.kt").readText()
        assertTrue("AdminErrors.text(app.sabbaq.admin.AdminErrors.codeOf(error))" in panel)
    }
}

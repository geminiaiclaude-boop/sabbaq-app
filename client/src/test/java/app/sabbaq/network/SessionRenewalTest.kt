package app.sabbaq.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review infra #2 and #3: the account calls (trial, code, account page, deletion, device move, admin check) did no
 * renewal and dropped the whole session on a 401, so the account page opened after an hour in the background wiped a
 * session the refresh token could still renew and the activation code then answered «انتهت الجلسة». The ride-app
 * profiles read had no renewal at all. Every authenticated call now renews before the token ages out and once on a
 * 401; only the auth server's refusal of the refresh token (or a session with no refresh token) ends the session.
 */
class SessionRenewalTest {
    private val source = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/network/SupabaseClient.kt")

    private fun body(signature: String): String {
        val start = source.indexOf(signature)
        assertTrue("$signature exists", start >= 0)
        val next = Regex("""\r?\n    (suspend fun |fun |private |internal |data class |/\*\*)""").find(source, start + signature.length)
        return source.substring(start, next?.range?.first ?: source.length)
    }

    @Test fun account_calls_renew_and_retry_once_instead_of_dropping_the_session() {
        listOf(
            "suspend fun startTrial()", "suspend fun deleteAccount()", "suspend fun accountIdentity()", "suspend fun redeemCode(",
        ).forEach { signature ->
            val text = body(signature)
            assertTrue("$signature goes through accountCall", "accountCall(" in text)
            assertFalse("$signature never drops the session on a 401", Regex("""code == 401\) sessions\.clearIfMatches""").containsMatchIn(text))
        }
        val helper = body("private suspend fun <T> accountCall(")
        assertTrue("renewed before it ages out", "renewIfDue()" in helper)
        assertTrue("a 401 renews once and sends again", "renewAccessToken()" in helper && "repeat(2)" in helper)
    }

    @Test fun calls_with_a_fresh_sign_in_token_drop_only_an_unrenewable_session() {
        // The token a sign-in screen holds may have been renewed: each drops the session it holds now (audit 03 M-01).
        listOf("suspend fun isAdmin(", "suspend fun checkLicenseAndBindDevice(", "private suspend fun transferOnce(").forEach { signature ->
            val text = body(signature)
            assertTrue(signature, Regex("""dropUnrenewable\((safeToken|live|token)\)""").containsMatchIn(text))
            assertFalse(signature, "sessions.clearIfMatches(" in text)
        }
        assertTrue("if (refreshToken == null) sessions.clearIfMatches(token)" in body("private fun dropUnrenewable("))
    }

    @Test fun profiles_and_telemetry_renew_on_a_401() {
        assertTrue("featureCall(" in body("suspend fun fetchRideProfiles()"))
        assertTrue("featureCall(" in body("suspend fun uploadOfferTelemetry("))
    }

    @Test fun every_proactive_renewal_goes_through_one_place_that_also_retries_a_failed_vault_write() {
        assertEquals(1, Regex("""RENEW_AFTER_MILLIS\) renewAccessToken\(\)""").findAll(source).count())
        val tick = body("private suspend fun renewIfDue()")
        assertTrue("vault.retry" in tick)
        assertEquals("only the vault writer saves the session", 1, Regex("""SessionVault\.save\(""").findAll(source).count())
        assertTrue("vault.save({ refreshToken }, deviceId)" in body("private fun persistSession("))
        // The exchange runs under the renewal lock in renewLocked (audit A4-01: waiting callers rotated the token again).
        assertTrue("renewLocked(current)" in body("private suspend fun renewAccessToken()"))
        assertTrue("vault.save({ refreshToken }, device)" in body("private suspend fun renewLocked("))
    }
}

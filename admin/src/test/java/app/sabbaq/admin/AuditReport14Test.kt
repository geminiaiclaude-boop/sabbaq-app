package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 14 §8 (0137): what the driver page reads about blocks and linked accounts. */
class AuditReport14Test {
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test fun a_block_match_carries_the_other_blocked_accounts() {
        val b = AdminSecurity.blockInfo(obj("""{"banned":false,"refused":true,"matches":[{"digest":"${"a".repeat(64)}","kind":"device",
            "reason":"r","others":[{"id":"x","name":"Ali","status":"banned"}]}]}"""))
        assertTrue(b.refused)
        assertEquals("Ali", b.matches.single().others.single().name)
    }

    @Test fun a_match_without_a_digest_is_dropped_and_an_old_server_is_empty() {
        assertTrue(AdminSecurity.blockInfo(obj("""{"matches":[{"kind":"device"}]}""")).matches.isEmpty())
        assertTrue(AdminSecurity.linked(obj("{}")).accounts.isEmpty())
    }

    @Test fun fingerprints_past_the_five_warn() {
        val l = AdminSecurity.linked(obj("""{"fingerprints":5,"fingerprints_past_cap":3,"accounts":[{"id":"y","links":["phone","device"]}]}"""))
        assertTrue(AdminSecurity.fingerprintWarning(l))
        assertEquals(listOf("device", "phone"), l.accounts.single().links)
        assertTrue(!AdminSecurity.fingerprintWarning(AdminSecurity.linked(obj("""{"fingerprints":5,"fingerprints_past_cap":0}"""))))
    }

    @Test fun every_link_kind_has_words() {
        listOf("device", "trial_device", "fingerprint", "phone", "referral").forEach {
            assertTrue(it, AdminSecurity.linkLabel(it, true) != it && AdminSecurity.linkLabel(it, false) != it)
        }
    }

    @Test fun the_number_sign_in_day_counts_only_failures() {
        val d = PhoneAccessDay(mapOf("login" to 9, "register" to 2, "wrong_password" to 4, "blocked" to 1, "limited" to 3), 5, 1, 0)
        assertEquals(5, d.failures)
    }
}

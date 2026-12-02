package app.sabbaq.ui.admin

import app.sabbaq.admin.AdminPayments
import app.sabbaq.admin.adminSocialRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The admin checks that lived in the shared code's tests until the administration became its own app (2026-11-23). */
class AdminFormsTest {
    @Test fun the_admin_list_and_settings_are_read() {
        val rows = AdminPayments.parseAdminRequests("""[{"id":3,"driver_id":"d","name":"سائق","phone":"+966500000000","country":"SA","months":12,
            "amount_minor":96000,"currency":"SAR","discount_pct":20,"reference":"R-1","receipt":"a/b.jpg","status":"pending","created_at":"2026-11-03T10:00:00Z"}]""")
        assertEquals(1, rows.size)
        assertEquals(20, rows[0].discountPct)
        assertEquals("a/b.jpg", rows[0].receipt)
        val s = AdminPayments.parseSettings("""{"countries":{"SA":{"currency":"SAR","enabled":true,"price_month":2000,"price_quarter":null,
            "iban":"SA0380000000608010167519","discount_year":20},"JO":{"currency":"JOD","enabled":false,"price_month":1000,"cliq":"X.JO"}},"pending":2}""")
        assertEquals(2, s.pending)
        assertTrue(s.countries["SA"]!!.enabled)
        assertNull(s.countries["SA"]!!.priceQuarter)
        assertEquals("X.JO", s.countries["JO"]!!.cliq)
        assertNotNull(app.sabbaq.payments.Payments.instant("2026-11-03T10:00:00.123456+00:00"))
    }
    @Test fun the_admin_form_names_a_mistake_before_the_server_does() {
        val good = mapOf("price_month" to "20", "iban" to "SA0380000000608010167519", "account_name" to "سبّاق", "whatsapp" to "966500000000")
        assertNull(validate("SA", good, enabled = true, ar = true))
        assertNotNull(validate("SA", good + ("price_month" to ""), enabled = true, ar = true))
        assertNotNull(validate("SA", good + ("iban" to "JO94CBJO0010000000000131000302"), enabled = true, ar = true))
        assertNotNull(validate("SA", good + ("discount_year" to "95"), enabled = true, ar = true))
        assertNotNull(validate("SA", good + ("whatsapp" to "+966"), enabled = true, ar = true))
        assertNotNull(validate("SA", good + ("account_name" to ""), enabled = true, ar = true))
        assertNull(validate("SA", good + ("account_name" to ""), enabled = false, ar = true))
        assertNull(validate("JO", mapOf("price_month" to "10", "cliq" to "SABBAQ.JO", "account_name" to "S"), enabled = true, ar = false))
    }

    /** S14 (batch 10): a nudge Android could not show reads as words in the diagnosis, not as its code. */
    @Test fun a_blocked_kill_nudge_has_a_label() {
        assertTrue(app.sabbaq.admin.AdminDiagnostics.reasonLabel("PAUSED", "kill_nudge_blocked") != "kill_nudge_blocked")
    }

    /** A4 (batch 12): an unreadable answer for «حسابات سبّاق» is a failed load with a retry, never blank rows that can be saved. */
    @Test fun a4_unreadable_social_links_are_a_failed_load() {
        assertEquals(null, adminSocialRows("<html>"))
        assertEquals(null, adminSocialRows("{}"))
        assertEquals(listOf(Triple("x", "https://x.com/s", true)),
            adminSocialRows("""[{"kind":"x","url":"https://x.com/s","enabled":true},{"url":"no kind"}]"""))
        val card = File("src/main/java/app/sabbaq/ui/admin/AdminSocialLinksCard.kt").readText()
        assertTrue("onClick = { reload++ }" in card)
    }
}

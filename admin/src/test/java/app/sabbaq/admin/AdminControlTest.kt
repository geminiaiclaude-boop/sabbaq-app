package app.sabbaq.admin

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The administration's control pages (0030): parsing the server's answers, the drivers file, the audit labels. */
class AdminControlTest {
    private fun obj(text: String) = Json.parseToJsonElement(text) as JsonObject
    private fun arr(text: String) = Json.parseToJsonElement(text) as JsonArray

    @Test fun home_reads_every_number_and_counts_what_waits() {
        val h = AdminControl.home(obj("""{"drivers":40,"new_7d":3,"monitoring":5,"online":9,"trial":7,"subscribed":20,"expired":6,"banned":1,
            "expiring_3d":4,"pending_payments":2,"support_unread":5,"support_open":3,"learning_waiting":1,"month_approved":8,
            "month_revenue":{"SAR":123000,"JOD":2500,"USD":1},"month_codes":2}"""))
        assertEquals(40, h.drivers); assertEquals(4, h.expiring3d); assertEquals(2, h.pendingPayments)
        assertEquals(3, h.supportOpen); assertEquals(1, h.learningWaiting)
        assertEquals(mapOf("SAR" to 123000L, "JOD" to 2500L), h.monthRevenue)
    }

    @Test fun home_without_fields_is_zero_not_a_crash() {
        val h = AdminControl.home(obj("{}"))
        assertEquals(0, h.drivers); assertEquals(0, h.pendingPayments); assertTrue(h.monthRevenue.isEmpty())
    }

    @Test fun revenue_keeps_valid_months_and_currencies() {
        val r = AdminControl.revenue(arr("""[{"month":"2026-11","codes":2,"transfers":[{"currency":"SAR","count":2,"amount_minor":123000,"month_1":0,"month_3":1,"month_12":1,"other":0},
            {"currency":"EUR","count":1,"amount_minor":5}]},{"month":"bad","transfers":[]},{"month":"2026-10","transfers":[],"codes":0}]"""))
        assertEquals(listOf("2026-11", "2026-10"), r.map { it.month })
        assertEquals(1, r[0].transfers.size)
        assertEquals(123000L, r[0].transfers[0].amountMinor)
        assertEquals(1, r[0].transfers[0].month12)
    }

    @Test fun audit_skips_broken_rows_and_unsafe_action_names() {
        val page = AdminControl.audit(obj("""{"items":[{"id":9,"at":"2026-11-03T10:00:00Z","action":"remove_admin","target":"x","actor":"a@b.c","target_name":"زد","detail":{"count":3}},
            {"action":"no_id"},{"id":7,"action":"grant_days","detail":{}}],"actions":["grant_days","Bad Action"]}"""))
        assertEquals(listOf(9L, 7L), page.items.map { it.id })
        assertEquals("count: 3", page.items[0].detail)
        assertEquals(null, page.items[1].detail)
        assertEquals(listOf("grant_days"), page.actions)
    }

    @Test fun drivers_file_guards_spreadsheet_formulas_and_keeps_arabic() {
        val csv = AdminControl.driversCsv(arr("""[{"name":"=HYPERLINK(\"x\")","phone":"+966500000001","status":"active","plan":"trial"},{"name":"أحمد","phone":"966500000002"}]"""))
        assertTrue(csv.startsWith("\uFEFF"))
        val lines = csv.removePrefix("\uFEFF").split("\r\n")
        assertEquals(3, lines.size)
        assertTrue(lines[1], lines[1].startsWith("\"'=HYPERLINK(\"\"x\"\")\""))
        assertTrue(lines[1], lines[1].contains("\"'+966500000001\""))
        assertTrue(lines[2].startsWith("\"أحمد\""))
    }

    @Test fun an_administrator_is_named_by_email_or_phone() {
        assertTrue(AdminControl.identityOk("owner@example.com"))
        assertTrue(AdminControl.identityOk("0551234567"))
        assertTrue(AdminControl.identityOk("+966 55 123 4567"))
        assertTrue(AdminControl.identityOk("00962791234567"))
        assertFalse(AdminControl.identityOk("0791234567"))
        assertFalse(AdminControl.identityOk("551234567"))
        assertFalse(AdminControl.identityOk("owner"))
        assertFalse(AdminControl.identityOk("12345"))
        assertFalse(AdminControl.identityOk("a@b"))
    }

    private fun jsonOf(text: String) = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject

    @Test fun only_an_explicit_ok_opens_an_account_deletion() {
        val open = AdminControl.deletionCheck(jsonOf("""{"ok":true,"active_subscription":true,"approved_transfers":2,"pending_transfers":1,"support_messages":5,"referrals":3}"""))
        assertEquals(AdminDeletionCheck(null, true, 2, 1, 5, 3), open)
        assertEquals("admin_account", AdminControl.deletionCheck(jsonOf("""{"ok":false,"error":"admin_account"}""")).refusal)
        assertEquals("unknown", AdminControl.deletionCheck(jsonOf("""{}""")).refusal)
        assertEquals("unknown", AdminControl.deletionCheck(jsonOf("""{"ok":"yes"}""")).refusal)
    }

    @Test fun a_deletion_needs_the_whole_word() {
        listOf("حذف", " حذف ", "DELETE", "delete").forEach { assertTrue(it, AdminControl.deletionWordOk(it)) }
        listOf("", "حذ", "نعم", "DELET", "حذف الحساب").forEach { assertFalse(it, AdminControl.deletionWordOk(it)) }
    }

    @Test fun every_action_the_server_audits_has_a_label() {
        val written = File("../supabase/migrations").listFiles { f -> f.name.endsWith(".sql") }!!.flatMap { f ->
            // Only a literal action in the second place (after the actor) is a fixed name.
            Regex("""insert into (?:public\.)?audit_log\s*\(\s*actor\s*,\s*action[^)]*\)\s*(?:values\s*\(\s*[^,]+,|select\s+[^,]+,)\s*'([a-z_]{3,48})'""",
                setOf(RegexOption.IGNORE_CASE)).findAll(f.readText()).map { it.groupValues[1] }.toList()
        }.toSet()
        assertTrue("found the audited actions", written.size >= 20)
        val missing = written - AdminControl.KNOWN_ACTIONS
        assertTrue("actions without a label: $missing", missing.isEmpty())
    }

    @Test fun changes_the_server_records_by_itself_read_as_words() {
        val label = AdminControl.actionLabel("app_config_update")
        assertTrue(label, label.contains("إعداد التطبيق") || label.contains("App setting"))
        assertEquals("something_new", AdminControl.actionLabel("something_new"))
        assertEquals("unknown_table_delete", AdminControl.actionLabel("unknown_table_delete"))
        // 0091: a decision on a learned word reads as words in the audit log.
        val decision = AdminControl.actionLabel("lexicon_proposals_update")
        assertTrue(decision, decision.contains("كلمة مقترحة") || decision.contains("Proposed word"))
    }
}

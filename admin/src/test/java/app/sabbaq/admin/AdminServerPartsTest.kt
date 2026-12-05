package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/** The panel's side of 0115 (review admin #9, #30, #32, #36, #37, #39, #41); the server's side is admin_review_0115_test.sql. */
class AdminServerPartsTest {
    private fun src(path: String) = File("src/main/java/app/sabbaq/$path").readText()

    // #9: a 1000-row table read pointed to a server export that did not exist.
    @Test fun the_codes_export_is_paged_from_the_server_and_whole() {
        val first = AdminRepository.exportPage("""{"total":3,"codes":[{"code":"A","days":30},{"code":"B","days":30}],"next":"B"}""")
        val second = AdminRepository.exportPage("""{"total":null,"codes":[{"code":"C","days":7,"batch":"x"}],"next":null}""")
        assertEquals("B", first.next)
        val all = first.codes + second.codes
        assertEquals(AdminRepository.ExportResult.Ready(3), AdminRepository.exportResult(all.size, true, first.total))
        assertEquals(AdminRepository.ExportResult.Incomplete, AdminRepository.exportResult(first.codes.size, true, first.total))
        assertEquals("a repeated row is not a whole file", AdminRepository.ExportResult.Incomplete, AdminRepository.exportResult(3, false, 3))
        val repo = src("admin/AdminRepository.kt")
        assertTrue("admin_export_codes" in repo)
        val export = repo.substringAfter("fun exportAvailableCodes", "").substringBefore("\n    suspend fun ")
        assertFalse("the export reads the server function, not the table", "adminRead(\"activation_codes\"" in export)
        assertFalse("secure server-side export" in src("ui/admin/AdminCodesSection.kt"))
    }

    // #30: the device list judged a device by its own rule while the counts used the server's.
    @Test fun a_device_reads_the_servers_state() {
        val now = Instant.parse("2026-11-20T12:00:00Z")
        val device = AdminDevice("b115b115b115b115", now.minusSeconds(60), "2.1", "diag:ok", liveState = "monitoring")
        assertTrue(FleetOverview.deviceState(device, now).startsWith(if (app.sabbaq.LocaleManager.isArabic()) "يراقب الآن" else "monitoring now"))
    }

    // #32, #36, #41: what the panel sends.
    @Test fun saves_carry_their_base_sends_carry_their_id_and_days() {
        val zones = src("admin/AdminZones.kt")
        assertTrue("put(\"p_expected\"" in zones)
        val repo = src("admin/AdminRepository.kt")
        assertTrue("put(\"p_client_id\", clientId)" in repo && "put(\"p_days\"" in repo)
        assertFalse("p_expires_at" in repo)
        assertTrue("put(\"promo_days\", days)" in src("ui/admin/AdminPaymentsCard.kt"))
    }

    // #37: a one-digit IBAN typo has the right shape.
    @Test fun the_iban_check_digits_are_checked() {
        assertTrue(AdminInputs.ibanChecksumOk("SA03 8000 0000 6080 1016 7519"))
        assertFalse(AdminInputs.ibanChecksumOk("SA0380000000608010167518"))
        assertTrue(AdminInputs.ibanChecksumOk("JO94CBJO0010000000000131000302"))
        assertFalse(AdminInputs.ibanChecksumOk("JO94CBJO0010000000000131000303"))
    }

    // #39: search, unread and the badge came from the 200 newest conversations.
    @Test fun the_inbox_is_searched_on_the_server() {
        val inbox = AdminRepository.inboxOf("""{"threads":[{"driver_id":"0f8fad5b-d9cb-469f-a165-70867728950e","driver_name":"علي","status":"open","admin_unread":2}],"total":120,"unread_total":9}""")
        assertEquals(1, inbox.threads.size); assertEquals(120, inbox.total); assertEquals(9, inbox.unreadTotal)
        val ui = src("ui/admin/AdminSupportSection.kt")
        assertTrue("AdminRepository.inbox(" in ui && "admin-support-older" in ui && "item(key = \"pager\")" in ui)
    }
}

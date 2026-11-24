package app.sabbaq.admin

import app.sabbaq.network.SupabaseClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Coordinator (0114): receipt photos no transfer request names are deleted daily, only receipt-shaped paths. */
class ReceiptOrphansTest {
    private val a = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private val b = "7c9e6679-7425-40de-944b-e07fc1f90ae7"

    @Test fun only_receipt_shaped_names_are_deleted() {
        val body = """["$a/$b.jpg", "$a/../$b.jpg", "$a/$b.png", "other/$b.jpg", "$a/$b.jpg", 7, null]"""
        assertEquals(listOf("$a/$b.jpg"), SupabaseClient.receiptOrphanPaths(body))
        assertEquals(emptyList<String>(), SupabaseClient.receiptOrphanPaths("""{"not":"a list"}"""))
    }

    @Test fun the_sweep_runs_with_the_support_sweep() {
        val panel = File("src/main/java/app/sabbaq/ui/admin/AdminPanel.kt").readText()
        assertTrue("SupabaseClient.adminDeleteReceiptOrphans()" in panel)
        val client = File("../client/src/main/java/app/sabbaq/network/SupabaseClient.kt").readText()
        assertTrue("adminDeleteOrphans(\"admin_receipt_orphans\", \"receipts\", RECEIPT_PATH)" in client)
    }
}

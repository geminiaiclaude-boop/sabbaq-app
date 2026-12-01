package app.sabbaq.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit 24 (the administration's leftovers in the drivers' screens and resources). */
class AuditReport24Test {
    private val repo = File("..").canonicalFile
    private fun src(path: String) = File(repo, path).readText()

    /** H-03: one flag hid the other names of a place from every driver; only the administration's editor hides them now. */
    @Test fun h03_drivers_see_the_other_names_field() {
        val zones = src("client/src/main/java/app/sabbaq/ui/ZonesPage.kt")
        assertTrue("showAliases: Boolean = true," in zones)
        // Folded until asked for or filled (audit 28 U-05), but there for every driver.
        assertTrue("if (showAliases && aliasesOpen) OutlinedTextField(" in zones)
        assertFalse("the driver's page leaves the field on", "showAliases = false" in zones)
        assertTrue("showAliases = false" in src("admin/src/main/java/app/sabbaq/ui/admin/AdminZonesCard.kt"))
    }

    /** H-02, N-01: the administration app names itself through ShellPanel; its drawer has no driver deletion page. */
    @Test fun h02_the_shell_takes_the_panels_words() {
        val main = src("client/src/main/java/app/sabbaq/ui/MainActivity.kt")
        assertTrue("class ShellPanel(" in main)
        assertTrue("if (panel == null) DrawerEntry(stringResource(R.string.ma_request_deletion)" in main)
        assertTrue("panel = app.sabbaq.ui.ShellPanel(" in src("admin/src/main/java/app/sabbaq/admin/AdminActivity.kt"))
    }

    /** N-02: the server's «admin_account» refusal reads as a neutral sentence in both languages. */
    @Test fun n02_the_refused_deletion_names_no_account_class() {
        val ar = "لا يمكن حذف هذا الحساب من التطبيق؛ تواصل مع إدارة سبّاق."
        assertTrue(ar in src("client/src/main/java/app/sabbaq/network/SupabaseClient.kt"))
        val refused = app.sabbaq.network.SupabaseWire.ClientRequestException(ar, failure = app.sabbaq.network.ClientFailure.ADMIN_ACCOUNT)
        assertEquals("This account cannot be deleted from the app; contact Sabbaq's administration.", DeletionErrorText.shown(refused, ar = false))
    }

    /** D-01: no «driver» route that nothing reads; D-04: no choice page wrapper. */
    @Test fun d01_d04_dead_paths_are_gone() {
        assertFalse("\"driver\"" in src("client/src/main/java/app/sabbaq/fleet/FloatingBubble.kt"))
        assertFalse("openApp(\"driver\")" in src("client/src/main/java/app/sabbaq/service/MonitoringTileService.kt"))
        assertFalse("val choosing" in src("client/src/main/java/app/sabbaq/ui/LoginScreen.kt"))
    }
}

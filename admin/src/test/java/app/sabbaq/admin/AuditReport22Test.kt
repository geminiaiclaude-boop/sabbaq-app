package app.sabbaq.admin

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit 22 (the admin panel's roadmap): the references it adds to reports 18–21. */
class AuditReport22Test {
    private fun src(path: String) = File("src/main/java/app/sabbaq/$path").readText()

    @Test fun s4_1_granting_days_needs_its_reason() {
        val d = src("ui/admin/AdminDriversSection.kt")
        val extend = d.substringAfter("modifier = Modifier.testTag(\"admin-extend\")").substringBefore("confirm = \"extend\"")
        assertTrue(extend, "reasonOk(note)" in extend)
    }

    @Test fun s2_2_the_owner_can_keep_the_panel_out_of_screenshots() {
        val a = src("admin/AdminActivity.kt")
        assertTrue("FLAG_SECURE" in a && "applySecureScreen(this)" in a)
        assertTrue("AdminPrefs.SECURE_SCREEN" in src("ui/admin/AdminControlCards.kt"))
    }

    @Test fun s4_1_the_phone_is_checked_for_a_lock_and_usb_debugging() {
        val c = src("ui/admin/AdminControlCards.kt")
        assertTrue("isDeviceSecure" in c && "ADB_ENABLED" in c)
    }
}

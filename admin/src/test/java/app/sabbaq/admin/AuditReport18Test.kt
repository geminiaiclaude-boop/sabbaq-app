package app.sabbaq.admin

import app.sabbaq.ui.admin.AdminRoles
import app.sabbaq.ui.admin.AdminSection
import app.sabbaq.ui.admin.AdminSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit 18: the administration app's lock, role, links and alerts. */
class AuditReport18Test {
    @Test fun c1_a_new_process_starts_locked_and_a_sign_in_opens() {
        AdminSession.clock = { 1_000L }
        AdminSession.clear()
        assertNotNull("a new process is locked", AdminSession.current().locked)
        assertTrue("the same session after a rotation", AdminSession.current() === AdminSession.current())
        AdminSession.fresh()
        assertNull("a fresh sign-in is open", AdminSession.current().locked)
        AdminSession.clear()
    }

    @Test fun c1_a_grant_never_lifts_the_lock() {
        val panel = File("src/main/java/app/sabbaq/ui/admin/AdminPanel.kt").readText()
        val grant = panel.substringAfter("result.getOrNull() == true -> Access.GRANTED.also {").substringBefore("}")
        assertFalse("unlock() on a grant", "unlock()" in grant)
        assertTrue("the phone's confirmation unlocks", "{ session.unlock(); attempt++ }" in panel)
    }

    @Test fun h1_a_role_this_panel_does_not_know_opens_only_home() {
        val r = AdminRoles.of("auditor")
        assertEquals(listOf(AdminSection.HOME), AdminRoles.sections(r))
        assertFalse(AdminRoles.can(r, AdminRoles.Ability.ACCOUNT))
        assertEquals("no role in the answer fails closed (Gemini 279 #179)", AdminRoles.UNKNOWN, AdminRoles.of(null))
    }

    @Test fun m4_a_notice_names_its_page() {
        assertEquals("payments", AdminDeepLink.targetOf("طلب تحويل جديد"))
        assertEquals("engine", AdminDeepLink.targetOf("تراجع تلقائي عن سياسة المحرك"))
        assertNull(AdminDeepLink.targetOf("رسالة"))
    }

    @Test fun s8_quiet_nights_keep_the_alarms() {
        assertTrue(AdminPrefs.quietNow(3)); assertFalse(AdminPrefs.quietNow(9))
        assertTrue(AdminPrefs.alarm("مهمة مجدولة متوقفة: x")); assertFalse(AdminPrefs.alarm("طلب تحويل جديد"))
    }

    @Test fun h3_no_file_function_of_the_administration_in_the_shared_client() {
        val client = File("../client/src/main/java/app/sabbaq/network/SupabaseClient.kt").readText()
        listOf("admin_clear_file", "admin_support_orphans", "admin_receipt_orphans", "fun adminDeleteFile").forEach {
            assertFalse(it, it in client)
        }
    }
}

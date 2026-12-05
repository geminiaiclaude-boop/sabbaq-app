package app.sabbaq.ui.admin

import app.sabbaq.admin.AdminInputs
import app.sabbaq.ui.SabbaqTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Owner, 2026-11-16: an administration result shown inside its card sat above or under a long page and was missed; it
 * floats at the top of the panel now. And the driver's page opens a WhatsApp chat with the driver.
 */
class AdminToastTest {
    @Test fun a_result_shows_once_and_an_equal_one_shows_again() {
        AdminToast.reset()
        val saved = success("Saved.")
        AdminToast.show(saved)
        val first = AdminToast.shownCount
        assertTrue(AdminToast.current === saved)
        AdminToast.show(saved)
        assertEquals("the same notice composed again is not shown twice", first, AdminToast.shownCount)
        AdminToast.show(success("Saved."))
        assertEquals("a second save with the same words shows again", first + 1, AdminToast.shownCount)
        AdminToast.dismiss()
        assertNull(AdminToast.current)
        AdminToast.reset()
    }

    @Test fun an_error_stays_until_tapped() {
        assertNull(AdminToast.lifetimeMs(failure("Could not save.")))
        assertEquals(AdminToast.SHOW_MS, AdminToast.lifetimeMs(success("Saved.")))
        assertEquals(AdminToast.SHOW_MS, AdminToast.lifetimeMs(AdminNotice("Loading…", SabbaqTone.Info)))
    }

    @Test fun no_action_result_is_drawn_inside_a_card_any_more() {
        val dir = File("src/main/java/app/sabbaq/ui/admin")
        val inline = Regex("""SabbaqAnimatedMessage\((\w+)\?\.text, \1\?\.tone""")
        val left = dir.listFiles()!!.filter { it.extension == "kt" && inline.containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(emptyList<String>(), left)
        val panel = File(dir, "AdminPanel.kt").readText()
        assertTrue("AdminToastHost(Modifier.align(Alignment.TopCenter))" in panel)
    }

    @Test fun the_driver_page_opens_whatsapp_with_the_driver() {
        assertEquals("966512345678", (AdminInputs.whatsapp("0512345678") as AdminInputs.Whatsapp.Valid).digits)
        assertEquals("a Jordanian mobile", "962791234567", (AdminInputs.whatsapp("0791234567") as AdminInputs.Whatsapp.Valid).digits)
        assertEquals("966512345678", (AdminInputs.whatsapp("+966 51 234 5678") as AdminInputs.Whatsapp.Valid).digits)
        assertFalse(AdminInputs.whatsapp("") is AdminInputs.Whatsapp.Valid)
        assertEquals("https://wa.me/966512345678?text=%D9%85%D8%B1%D8%AD%D8%A8%D9%8B%D8%A7%20Ali",
            AdminInputs.whatsappLink("966512345678", "مرحبًا Ali"))
        val page = File("src/main/java/app/sabbaq/ui/admin/AdminDriversSection.kt").readText()
        assertTrue("admin-driver-whatsapp" in page)
        assertTrue("AdminInputs.whatsappLink(digits, greeting)" in page)
    }
}

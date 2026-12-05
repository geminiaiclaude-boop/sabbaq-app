package app.sabbaq.admin

import app.sabbaq.fleet.SocialLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The links as the administrator saves them (moved with the code, audit 23 A-12). */
class AdminSocialLinksTest {
    @Test fun a_whatsapp_share_link_with_tracking_parameters_is_saved_as_its_plain_invite() {
        val shared = "https://chat.whatsapp.com/LIlvbLi1yEFBcF2oqnDK1f?s=cl&p=a&iam=2"
        assertFalse(SocialLinks.valid("whatsapp_group", shared))
        val stored = AdminSocialLinks.normalize("whatsapp_group", shared)
        assertEquals("https://chat.whatsapp.com/LIlvbLi1yEFBcF2oqnDK1f", stored)
        assertTrue(SocialLinks.valid("whatsapp_group", stored))
        assertEquals("https://whatsapp.com/channel/0029Va", AdminSocialLinks.normalize("whatsapp_channel", " https://whatsapp.com/channel/0029Va?mode=r#x "))
        // Other platforms keep their parameters (a YouTube link needs ?v=).
        assertEquals("https://www.youtube.com/watch?v=abc", AdminSocialLinks.normalize("youtube", "https://www.youtube.com/watch?v=abc"))
    }

    /** 0069: the quick button takes a group, a channel or a number typed as the administration knows it. */
    @Test fun the_quick_button_takes_an_invite_or_a_number() {
        assertEquals("https://wa.me/966501234567", AdminSocialLinks.normalize("whatsapp_quick", "0501234567"))
        assertEquals("https://wa.me/966501234567", AdminSocialLinks.normalize("whatsapp_quick", "+966 50 123 4567"))
        assertEquals("https://wa.me/962791234567", AdminSocialLinks.normalize("whatsapp_quick", "00962791234567"))
        assertEquals("https://wa.me/966501234567", AdminSocialLinks.normalize("whatsapp_quick", "٠٥٠١٢٣٤٥٦٧"))
        assertEquals("https://chat.whatsapp.com/Abc123", AdminSocialLinks.normalize("whatsapp_quick", "https://chat.whatsapp.com/Abc123?s=cl"))
        listOf("https://wa.me/966501234567", "https://chat.whatsapp.com/Abc123", "https://whatsapp.com/channel/0029Va")
            .forEach { assertTrue(it, SocialLinks.valid("whatsapp_quick", it)) }
        assertFalse(SocialLinks.valid("whatsapp_quick", "https://wa.me.evil.com/966501234567"))
        assertFalse(SocialLinks.valid("whatsapp_quick", "https://wa.me/12"))
        assertFalse(SocialLinks.valid("whatsapp_quick", AdminSocialLinks.normalize("whatsapp_quick", "call me")))
        // The button is not one of the community rows.
        val list = SocialLinks.parse("""[{"kind":"whatsapp_quick","url":"https://wa.me/966501234567"},{"kind":"tiktok","url":"https://www.tiktok.com/@s"}]""")
        assertEquals(listOf("whatsapp_quick", "tiktok"), list.map { it.kind })
    }
    @Test fun every_platform_has_an_example_that_passes() {
        SocialLinks.KINDS.forEach { kind -> assertTrue(kind, AdminSocialLinks.example(kind).startsWith("https://")) }
    }

    @Test fun numbers_become_international_links() {
        assertEquals("https://wa.me/966501234567", AdminSocialLinks.numberLink("0501234567"))
        assertEquals("https://wa.me/962791234567", AdminSocialLinks.numberLink("0791234567"))
        assertEquals("https://wa.me/966501234567", AdminSocialLinks.numberLink("۰۵۰۱۲۳۴۵۶۷"))
        assertEquals(null, AdminSocialLinks.numberLink("0123456789"))
    }
}

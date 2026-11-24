package app.sabbaq.fleet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Audit A4-20: local Jordanian numbers and Persian digits become a working WhatsApp link; a disguised address is refused. */
class SocialNumberLinkTest {
    @Test fun numbers_become_international_links() {
        assertEquals("https://wa.me/966501234567", SocialLinks.numberLink("0501234567"))
        assertEquals("https://wa.me/962791234567", SocialLinks.numberLink("0791234567"))
        assertEquals("https://wa.me/966501234567", SocialLinks.numberLink("۰۵۰۱۲۳۴۵۶۷"))
        assertEquals(null, SocialLinks.numberLink("0123456789"))
    }

    @Test fun an_announcement_link_must_name_its_host_plainly() {
        assertFalse(app.sabbaq.notifications.Announcements.validUrl("https://sabbaq.app@evil.example/x"))
        assertFalse(app.sabbaq.notifications.Announcements.validUrl("https://example.com/‮gpj.apk"))
    }
}

package app.sabbaq.fleet

import org.junit.Assert.assertFalse
import org.junit.Test

/** Audit A4-20: a disguised announcement address is refused (the number links moved to the administration app). */
class AnnouncementLinkTest {
    @Test fun an_announcement_link_must_name_its_host_plainly() {
        assertFalse(app.sabbaq.notifications.Announcements.validUrl("https://sabbaq.app@evil.example/x"))
        assertFalse(app.sabbaq.notifications.Announcements.validUrl("https://example.com/\u202Egpj.apk"))
    }
}

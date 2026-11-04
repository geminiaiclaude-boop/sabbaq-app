package app.sabbaq.fleet

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sabbaq's social links (0032): only the platform's own https links, the same rule as the server. */
class SocialLinksTest {
    @Test fun the_platform_links_open_and_look_alikes_never_do() {
        assertTrue(SocialLinks.valid("whatsapp_group", "https://chat.whatsapp.com/AbCdEf123"))
        assertTrue(SocialLinks.valid("tiktok", "https://www.tiktok.com/@sabbaq"))
        assertTrue(SocialLinks.valid("tiktok", "https://vm.tiktok.com/ZSabc/"))
        assertTrue(SocialLinks.valid("facebook", "https://www.facebook.com/sabbaq"))
        assertTrue(SocialLinks.valid("facebook", "https://fb.com/sabbaq"))
        assertTrue(SocialLinks.valid("youtube", "https://youtu.be/abc"))
        assertTrue(SocialLinks.valid("telegram", "https://t.me/sabbaq"))

        assertFalse("http", SocialLinks.valid("tiktok", "http://www.tiktok.com/@sabbaq"))
        assertFalse("another domain", SocialLinks.valid("tiktok", "https://evil.example.com/@sabbaq"))
        assertFalse("look-alike host", SocialLinks.valid("whatsapp_group", "https://chat.whatsapp.com.evil.com/AbC"))
        assertFalse("look-alike host", SocialLinks.valid("facebook", "https://facebook.com.evil.com/x"))
        assertFalse("a facebook link as tiktok", SocialLinks.valid("tiktok", "https://www.facebook.com/sabbaq"))
        assertFalse("spaces", SocialLinks.valid("facebook", "https://www.facebook.com/sab baq"))
        assertFalse("unknown platform", SocialLinks.valid("myspace", "https://myspace.com/x"))
        assertFalse("too long", SocialLinks.valid("facebook", "https://www.facebook.com/" + "a".repeat(300)))
    }

    @Test fun only_valid_links_are_kept_in_the_platforms_order() {
        val list = SocialLinks.parse("""[{"kind":"tiktok","url":"https://www.tiktok.com/@sabbaq"},
            {"kind":"facebook","url":"https://evil.com/x"},{"kind":"whatsapp_group","url":"https://chat.whatsapp.com/Abc"},{"kind":"x"}]""")
        assertEquals(listOf("whatsapp_group", "tiktok"), list.map { it.kind })
        assertEquals(emptyList<SocialLink>(), SocialLinks.parse("not json"))
    }

    @Test fun every_platform_has_a_name_and_an_example_that_passes() {
        SocialLinks.KINDS.forEach { kind ->
            assertFalse(kind, SocialLinks.label(kind) == kind)
            assertTrue(kind, SocialLinks.example(kind).startsWith("https://"))
        }
    }

    @Test fun the_server_checks_the_same_rules() {
        val sql = File("../supabase/migrations/0032_social_links.sql").readText()
        val server = Regex("""when '([a-z_]+)' then '([^']+)'""").findAll(sql.substringAfter("social_link_ok"))
            .associate { it.groupValues[1] to it.groupValues[2].replace("\\\\", "\\") }
        val phone = SocialLinks.PATTERNS.mapValues { it.value }
        assertEquals(phone.keys, server.keys)
        phone.forEach { (kind, rule) -> assertEquals(kind, rule, server[kind]) }
        assertEquals(SocialLinks.KINDS.toSet(), phone.keys)
    }

    @Test fun a_whatsapp_share_link_with_tracking_parameters_is_saved_as_its_plain_invite() {
        val shared = "https://chat.whatsapp.com/LIlvbLi1yEFBcF2oqnDK1f?s=cl&p=a&iam=2"
        assertFalse(SocialLinks.valid("whatsapp_group", shared))
        val stored = SocialLinks.normalize("whatsapp_group", shared)
        assertEquals("https://chat.whatsapp.com/LIlvbLi1yEFBcF2oqnDK1f", stored)
        assertTrue(SocialLinks.valid("whatsapp_group", stored))
        assertEquals("https://whatsapp.com/channel/0029Va", SocialLinks.normalize("whatsapp_channel", " https://whatsapp.com/channel/0029Va?mode=r#x "))
        // Other platforms keep their parameters (a YouTube link needs ?v=).
        assertEquals("https://www.youtube.com/watch?v=abc", SocialLinks.normalize("youtube", "https://www.youtube.com/watch?v=abc"))
    }
}

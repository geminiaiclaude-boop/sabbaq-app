package app.sabbaq.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 14 §8.1 (0137): the phones signed in to the account. */
class SignedInPhonesTest {
    @Test fun the_list_and_the_current_phone() {
        val l = SignedInPhones.parse("""[{"id":"a","used_at":"2026-11-27 10:00:00+00","device":"Mozilla/5.0 (Linux; Android 14; SM-A525F Build/UP1A)","current":true},
            {"id":"b","used_at":null,"device":null,"current":false}]""")!!
        assertEquals(2, l.size)
        assertTrue(l[0].current)
        assertEquals("SM-A525F", SignedInPhones.deviceName(l[0].device))
        assertNull(l[1].usedAt)
    }

    @Test fun an_answer_that_is_not_the_list_is_a_failure() {
        assertNull(SignedInPhones.parse("""{"message":"x"}"""))
        assertEquals(0, SignedInPhones.parse("[]")!!.size)
    }

    /** 2026-12-05: OkHttp's own agent named every phone «okhttp/4.12.0»; the app now sends the phone's maker and model. */
    @Test fun each_phone_by_its_name() {
        val agent = app.sabbaq.network.DeviceAgent.build("2.0.4-20261205.1902", "14", "samsung", "SM-A525F")
        assertEquals("Sabbaq/2.0.4-20261205.1902 (Android 14; Samsung SM-A525F)", agent)
        assertEquals("Samsung SM-A525F", SignedInPhones.deviceName(agent))
        assertEquals("Google Pixel 7", app.sabbaq.network.DeviceAgent.phone("Google", "Pixel 7"))
        assertEquals("Google Pixel 7", app.sabbaq.network.DeviceAgent.phone("Google", "Google Pixel 7"))
        // Not ASCII in a header would break every call: dropped, never sent.
        assertEquals("Xiaomi 13", app.sabbaq.network.DeviceAgent.phone("Xiaomi", "13™"))
        assertNull(SignedInPhones.deviceName("okhttp/4.12.0"))
        assertNull(SignedInPhones.deviceName(null))
    }

    @Test fun this_phone_first_then_the_newest_and_idle_ones_said() {
        val now = java.time.Instant.parse("2026-12-05T12:00:00Z")
        val l = SignedInPhones.ordered(listOf(
            SignedInPhone("old", now.minusSeconds(40L * 86_400), null, false),
            SignedInPhone("me", now.minusSeconds(3_600), null, true),
            SignedInPhone("new", now.minusSeconds(60), null, false)))
        assertEquals(listOf("me", "new", "old"), l.map { it.id })
        assertTrue(SignedInPhones.idle(l[2], now))
        assertTrue(!SignedInPhones.idle(l[1], now))
        // This phone is never idle, however old its last refresh.
        assertTrue(!SignedInPhones.idle(SignedInPhone("me", now.minusSeconds(90L * 86_400), null, true), now))
    }

    /** 2026-12-05 (owner: «عشرين جهاز»): one row per phone, its sign-ins together; this phone alone; idle phones said. */
    @Test fun twenty_sign_ins_are_one_row_per_phone() {
        val now = java.time.Instant.parse("2026-12-05T12:00:00Z")
        val a = "Sabbaq/2.0.4 (Android 14; Samsung SM-A525F)"
        val list = buildList {
            add(SignedInPhone("me", now, a, true))
            // The same model signed in five times on another phone, and old sign-ins that named no phone.
            repeat(5) { add(SignedInPhone("s$it", now.minusSeconds(3_600L * (it + 1)), a, false)) }
            repeat(14) { add(SignedInPhone("o$it", now.minusSeconds(40L * 86_400 + it), "okhttp/4.12.0", false)) }
        }
        val g = SignedInPhones.grouped(list)
        assertEquals(3, g.size)
        assertTrue("this phone first and alone", g[0].current && g[0].sessions.size == 1)
        assertEquals(5, g[1].sessions.size)
        assertEquals("Samsung SM-A525F", g[1].name)
        assertEquals(14, g[2].endable.size)
        assertNull(g[2].name)
        assertTrue(SignedInPhones.idle(g[2], now))
        assertTrue(!SignedInPhones.idle(g[1], now))
        assertTrue("this phone's own sign-in is never ended from its row", g[0].endable.isEmpty())
    }
}

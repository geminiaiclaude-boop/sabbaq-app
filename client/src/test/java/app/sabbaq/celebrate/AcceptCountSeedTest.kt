package app.sabbaq.celebrate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review infra #19: the accept count lived only in the phone's preferences, so a reinstall or a new phone celebrated
 * «أول طلب» and the milestones again (handbook §4, each gain once). The licence answer's confirmed_accepts seeds it.
 */
class AcceptCountSeedTest {
    @Test fun a_driver_with_600_accepts_on_a_fresh_phone_gets_no_first_accept() {
        val next = CelebrationRules.seededCount(local = 0, server = 600) + 1
        assertNull(CelebrationRules.accepts(next))
        assertEquals("the next milestone is still celebrated", 1000, CelebrationRules.seededCount(0, 999) + 1)
    }

    @Test fun without_the_server_s_number_nothing_changes() {
        assertEquals(0, CelebrationRules.seededCount(0, null))
        assertEquals("the phone's own count is never lowered", 12, CelebrationRules.seededCount(12, 3))
        assertTrue(CelebrationRules.accepts(CelebrationRules.seededCount(0, null) + 1)?.occasion == Occasion.FIRST_ACCEPT)
    }

    @Test fun the_licence_answer_carries_it_to_the_count() {
        val center = File("src/main/java/app/sabbaq/celebrate/CelebrationCenter.kt").readText()
        assertTrue("CelebrationRules.seededCount(local, server)" in center)
        val client = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/network/SupabaseClient.kt")
        assertTrue("response[\"confirmed_accepts\"]" in client)
    }
}

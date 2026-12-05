package app.sabbaq.support

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review infra #18: a rate-limited message was skipped by later flushes (message 3 could go before 2) and never sent
 * again without the driver's tap. It now holds the line until its hour is over, then goes by itself.
 */
class SupportRateLimitTest {
    private fun msg(id: String, rateLimited: Boolean = false, at: Long = 0L, rejected: Boolean = false) =
        PendingSupportMessage(id, "body", 0L, rateLimited = rateLimited, retryAfterAt = at, rejected = rejected)

    @Test fun a_rate_limited_message_holds_the_line_then_goes_by_itself() {
        val pending = listOf(msg("2", rateLimited = true, at = 10_000), msg("3"))
        assertNull("message 3 never goes before 2", SupportConversation.nextToSend(pending, nowMs = 5_000))
        assertEquals("2", SupportConversation.nextToSend(pending, nowMs = 10_000)?.clientId)
    }

    @Test fun refused_for_good_is_skipped_and_old_saved_flags_are_due() {
        assertEquals("3", SupportConversation.nextToSend(listOf(msg("2", rejected = true), msg("3")), 0)?.clientId)
        assertEquals("saved by an older build (no time)", "2", SupportConversation.nextToSend(listOf(msg("2", rateLimited = true)), 1)?.clientId)
    }

    @Test fun the_flush_uses_the_rule_and_schedules_the_retry() {
        val repo = File("src/main/java/app/sabbaq/support/SupportRepository.kt").readText()
        assertTrue("SupportConversation.nextToSend(outbox.pending, System.currentTimeMillis())" in repo)
        assertTrue("retryWhenDue(key," in repo)
    }
}

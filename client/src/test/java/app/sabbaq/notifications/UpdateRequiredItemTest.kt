package app.sabbaq.notifications

import app.sabbaq.network.LicenseState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Review infra #13: «update required» had one fixed id; addLocal refuses an id already present or dismissed, so a
 * second required update within the inbox's retention never notified, and the stale item stayed after updating.
 */
class UpdateRequiredItemTest {
    private val now = 1_700_000_000_000L
    private val until = Instant.ofEpochSecond(now / 1000 + 90 * 86_400)
    private fun facts(required: Boolean, min: Long) = AccountFacts(LicenseState.ACTIVE, until, null, until, updateRequired = required, requiredMinCode = min)

    @Test fun a_second_required_update_is_a_new_item_and_the_first_is_gone() {
        var mark = AccountMark(state = "ACTIVE", welcomed = true)
        var inbox = InboxState()
        fun step(f: AccountFacts) {
            val (out, next) = NotificationRules.accountChanges(mark, f, now)
            out.forEach { inbox = NotificationInbox.addLocal(inbox, it, now, Long.MAX_VALUE) }
            if (!f.updateRequired) inbox = NotificationInbox.removeLocal(inbox, NotificationTemplates.UPDATE_REQUIRED_PREFIX)
            mark = next
        }
        step(facts(true, 100))
        assertEquals(listOf("local:update-required100"), inbox.items.map { it.id }.filter { it.startsWith("local:update") })
        step(facts(false, 0))
        assertTrue("the stale item goes after updating", inbox.items.none { it.id.startsWith("local:update-required") })
        step(facts(true, 200))
        assertEquals(listOf("local:update-required200"), inbox.items.map { it.id }.filter { it.startsWith("local:update") })
    }

    @Test fun a_higher_minimum_while_still_required_is_announced_once_more() {
        val (first, mark) = NotificationRules.accountChanges(AccountMark(state = "ACTIVE", welcomed = true), facts(true, 100), now)
        assertEquals(1, first.count { it.id.startsWith("local:update-required") })
        assertTrue(NotificationRules.accountChanges(mark, facts(true, 100), now).first.none { it.id.startsWith("local:update-required") })
        assertEquals(1, NotificationRules.accountChanges(mark, facts(true, 150), now).first.count { it.id.startsWith("local:update-required") })
    }

    @Test fun a_mark_saved_by_an_older_build_does_not_announce_again() {
        val old = AccountMark(state = "ACTIVE", welcomed = true, updateNotified = true)
        assertTrue(NotificationRules.accountChanges(old, facts(true, 100), now).first.none { it.id.startsWith("local:update-required") })
    }
}

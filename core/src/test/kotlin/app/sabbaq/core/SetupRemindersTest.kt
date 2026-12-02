package app.sabbaq.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Install-to-use reminders raised with the app closed (2026-11-03): each once, the most relevant one. */
class SetupRemindersTest {
    private val day = SetupReminders.DAY_MS
    private val base = SetupReminders.Facts(installedAtMs = 0, signedIn = true, setupComplete = true, everStarted = true,
        monitoringOn = false, lastStartedAtMs = 0, paidOrTrial = true)

    @Test fun nothing_in_the_first_hours() {
        assertNull(SetupReminders.due(base.copy(signedIn = false), day / 4, emptySet()))
    }

    @Test fun sign_in_then_again_after_three_days() {
        val f = base.copy(signedIn = false)
        assertEquals("sign_in_1", SetupReminders.due(f, day, emptySet())?.second)
        assertNull(SetupReminders.due(f, day + 1, setOf("sign_in_1")))
        assertEquals("sign_in_3", SetupReminders.due(f, 3 * day, setOf("sign_in_1"))?.second)
    }

    @Test fun finish_setup_then_first_start() {
        assertEquals(SetupReminders.Reminder.FINISH_SETUP, SetupReminders.due(base.copy(setupComplete = false), day, emptySet())?.first)
        assertEquals(SetupReminders.Reminder.FIRST_START, SetupReminders.due(base.copy(everStarted = false), day, emptySet())?.first)
        assertNull("no subscription, no push to start", SetupReminders.due(base.copy(everStarted = false, paidOrTrial = false), day, emptySet()))
    }

    @Test fun come_back_once_per_idle_streak() {
        val f = base.copy(lastStartedAtMs = 10 * day)
        assertNull(SetupReminders.due(f, 12 * day, emptySet()))
        val first = SetupReminders.due(f, 13 * day, emptySet())
        assertEquals(SetupReminders.Reminder.COME_BACK, first?.first)
        assertNull(SetupReminders.due(f, 20 * day, setOf(first!!.second)))
        assertNull("running now", SetupReminders.due(f.copy(monitoringOn = true), 13 * day, emptySet()))
    }

    /** Gemini 279 #66: a second account on the phone is reminded of its own first start; the phone's reminders stay. */
    @Test fun n66_new_account_keeps_phone_reminders_only() {
        val shown = setOf("sign_in_1", "finish_setup_3", "first_start", "come_back_20400")
        assertEquals(setOf("sign_in_1", "finish_setup_3"), SetupReminders.keptForNewAccount(shown))
        val facts = SetupReminders.Facts(0L, signedIn = true, setupComplete = true, everStarted = false, monitoringOn = false,
            lastStartedAtMs = 0L, paidOrTrial = true)
        val now = 2 * SetupReminders.DAY_MS
        assertNull(SetupReminders.due(facts, now, shown))
        assertEquals(SetupReminders.Reminder.FIRST_START, SetupReminders.due(facts, now, SetupReminders.keptForNewAccount(shown))?.first)
    }
}

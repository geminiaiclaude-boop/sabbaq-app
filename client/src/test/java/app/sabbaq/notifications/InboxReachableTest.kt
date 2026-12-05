package app.sabbaq.notifications

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A server notification tapped on the phone disappears from the shade, so the inbox is the only place it stays
 * (owner 2026-11-19: «عند الضغط عليها تختفي ولا اجدها تاني»). The guard and autoheal notices go to administrators, and
 * the admin panel had no bell: the tap opened a page without them. The bell follows the session, not the driver role,
 * and the tap opens the inbox itself.
 */
class InboxReachableTest {
    private val main = File("src/main/java/app/sabbaq/ui/MainActivity.kt").readText()
    private val sync = File("src/main/java/app/sabbaq/notifications/NotificationSyncJob.kt").readText()

    @Test fun an_administrator_has_the_bell_too() {
        assertFalse("the bell is not inside the driver-only actions",
            Regex("""if \(showDriverActions\) \{[^}]*NotificationBell""").containsMatchIn(main))
        assertTrue(main.contains("if (showBell) NotificationBell("))
        assertTrue(main.contains("showBell = isAuthenticated"))
        assertTrue("the inbox syncs on resume in either panel", main.contains("if (isAuthenticated && event == androidx.lifecycle.Lifecycle.Event.ON_RESUME)"))
    }

    @Test fun tapping_an_inbox_alert_opens_the_inbox() {
        assertTrue(sync.contains("it.title, it.body, MainActivity.ROUTE_NOTIFICATIONS)"))
        assertTrue(sync.contains("intent.putExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE, route)"))
        assertTrue(main.contains("ROUTE_NOTIFICATIONS -> {"))
        assertTrue(main.contains("notificationRequests > handledNotificationRequests"))
    }
}

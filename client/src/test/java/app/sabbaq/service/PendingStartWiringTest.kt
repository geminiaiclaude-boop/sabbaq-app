package app.sabbaq.service

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wish kept from a failed start runs when the phone becomes ready (Accessibility connects, Sabbaq opens), and the
 * «offer arrived, Sabbaq stopped» reminder starts Sabbaq in one tap (2026-11-11: 32 685 offers blocked, 11 reminders
 * that only opened the app). Source checks: these paths are Android-only.
 */
class PendingStartWiringTest {
    private fun src(path: String) = File(path).takeIf { it.exists() }?.readText() ?: File("app/$path").readText()

    @Test fun a_ready_phone_runs_the_kept_start() {
        assertTrue(src("src/main/java/app/sabbaq/service/SabbaqA11yService.kt").contains("MonitoringStarter.tryPending(this, \"a11y\")"))
        assertTrue(src("src/main/java/app/sabbaq/ui/MainActivity.kt").contains("MonitoringStarter.tryPending(this, \"app\")"))
        val settings = src("src/main/java/app/sabbaq/Settings.kt")
        assertTrue(settings.contains("PendingStart.forgets(cause)") && settings.contains("PendingStart.remembers(cause)"))
        assertTrue(src("src/main/java/app/sabbaq/fleet/FloatingBubble.kt").contains("Settings.startPendingAtMs = System.currentTimeMillis()"))
    }

    /** 2026-11-13: two drivers had monitoring «on» with the accessibility service off, reading no offer at all. */
    @Test fun no_start_path_runs_without_the_accessibility_service() {
        val bubble = src("src/main/java/app/sabbaq/fleet/FloatingBubble.kt")
        assertTrue(bubble.indexOf("DeviceHealthProbe.accessibilityEnabled(ctx)") in 0 until bubble.indexOf("Settings.monitoringWanted = true"))
        val starter = src("src/main/java/app/sabbaq/service/MonitoringStarter.kt")
        assertTrue(starter.indexOf("DeviceHealthProbe.accessibilityEnabled(context)") in 0 until starter.indexOf("Settings.monitoringWanted = true"))
        assertTrue(src("src/main/java/app/sabbaq/ui/SettingsScreen.kt").contains("!accessibilityEnabled"))
    }

    @Test fun the_reminder_starts_sabbaq_in_one_tap() {
        val reminder = src("src/main/java/app/sabbaq/service/PausedOfferReminder.kt")
        assertTrue(reminder.contains(".addAction(") && reminder.contains("ROUTE_START") && reminder.contains("FLAG_IMMUTABLE"))
        val main = src("src/main/java/app/sabbaq/ui/MainActivity.kt")
        assertTrue(main.contains("MonitoringStarter.start(this)"))
        // MainActivity is exported: the start needs the reminder's one-time secret, checked before starting.
        assertTrue(main.indexOf("takeStartToken(token)") in 0 until main.indexOf("MonitoringStarter.start(this)"))
        assertTrue(reminder.contains("EXTRA_START_TOKEN") && reminder.contains("randomUUID()"))
    }
}

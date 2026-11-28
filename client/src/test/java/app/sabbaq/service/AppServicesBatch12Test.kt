package app.sabbaq.service

import app.sabbaq.fleet.BubbleEdge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The app items of the batch-12 review (A1 to A6); each test fails on the code before its fix. */
class AppServicesBatch12Test {
    private val keeper = (app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/service/KeeperService.kt") + "\n" + File("src/main/java/app/sabbaq/service/KeeperNotifications.kt").readText()).replace("\r\n", "\n")
    private fun body(source: String, signature: String) = source.substringAfter(signature).substringBefore("\n    }\n")

    /**
     * A1: a restart without coverage past the saved paid period waits for the network, as every later minute does;
     * it stopped monitoring with a «stopped» alert, and the watchdog restarted it into the same stop every 15 minutes.
     */
    @Test fun a1_a_restart_without_coverage_waits_for_the_network() {
        val monitor = body(keeper, "private suspend fun monitor()")
        assertTrue("KeeperLicense.unconfirmed(restored, Settings.subscriptionEndsAtMs" in monitor)
        assertTrue("KeeperLicense.Action.PAUSE -> pauseForOutage()" in monitor)
        assertTrue("the engine stays gated while it waits", "if (!pausedForOutage) {" in monitor)
        assertFalse("stillPaid" in monitor)
        val now = 5_000L
        assertEquals(KeeperLicense.Action.PAUSE, KeeperLicense.unconfirmed(null, now - 1, now))
        assertEquals(KeeperLicense.Action.STOP, KeeperLicense.unconfirmed(false, now + 60_000, now))
    }

    /** A2: the floating control's margins are density-independent; in raw pixels they shrank on dense screens. */
    @Test fun a2_the_floating_control_margins_follow_the_screen_density() {
        assertEquals(300..1950, BubbleEdge.yRange(2400, 0, 3f))
        assertEquals(100..2250, BubbleEdge.yRange(2400, 0, 1f))
        assertEquals("a screen too short keeps the top margin", 300..300, BubbleEdge.yRange(500, 200, 3f))
    }

    /** A3: a refused notification permission never stops monitoring from the dashboard; it is asked for, not required. */
    @Test fun a3_the_dashboard_never_stops_monitoring_for_notifications() {
        val screen = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/ui/SettingsScreen.kt").replace("\r\n", "\n")
        val refresh = body(screen, "fun refreshRuntimePrerequisites()")
        assertFalse("!notifications) {" in refresh)
        assertTrue("persistedActive && !a11y" in refresh)
        assertFalse("ss_stop_notifications_off" in screen)
    }

    /** A5: a retried payment request sends the receipt already uploaded; each retry stored another copy. */
    @Test fun a5_a_retried_payment_uploads_its_receipt_once() = kotlinx.coroutines.runBlocking {
        val once = app.sabbaq.payments.ReceiptOnce()
        var uploads = 0
        val photo = byteArrayOf(1, 2, 3)
        val upload: suspend (ByteArray) -> Result<String> = { uploads++; Result.success("me/$uploads.jpg") }
        assertEquals("me/1.jpg", once.path(photo, upload).getOrThrow())
        assertEquals("the retry", "me/1.jpg", once.path(photo, upload).getOrThrow())
        assertEquals(1, uploads)
        // The same bytes are the same receipt, even as a new array; other bytes are another photo.
        assertEquals("the same photo again", "me/1.jpg", once.path(byteArrayOf(1, 2, 3), upload).getOrThrow())
        assertEquals("another photo is uploaded", "me/2.jpg", once.path(byteArrayOf(4, 5, 6), upload).getOrThrow())
        val failing = app.sabbaq.payments.ReceiptOnce()
        assertTrue(failing.path(photo) { Result.failure(IllegalStateException()) }.isFailure)
        assertEquals("a failed upload is tried again", "me/3.jpg", failing.path(photo, upload).getOrThrow())
        val card = File("src/main/java/app/sabbaq/ui/TransferPaymentCard.kt").readText()
        assertTrue("receiptOnce.path(bytes," in card)
    }

    /** A6: a password reset with a short code marks the code field; the sign-in button answered with nothing. */
    @Test fun a6_a_short_reset_code_is_shown() {
        val login = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/ui/LoginScreen.kt")
        assertTrue("resetError = passwordValidationRequested && forgot && resetCode.length != 6" in login)
        assertTrue("isError = resetError" in login)
    }
}

package app.sabbaq.admin

import app.sabbaq.core.DeviceHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Review admin #16: the driver page drew 8 of the 14 heartbeat flags and coloured «restricted» green. */
class HeartbeatFlagsTest {
    private val health = DeviceHealth(
        accessibilityEnabled = true, serviceConnected = true, monitoringActive = true, disclosureAccepted = true,
        signedIn = true, licenseValid = true, targetInstalled = true, batteryUnrestricted = true,
        backgroundRestricted = true, notificationsEnabled = true, powerSaveMode = true, networkAvailable = true,
        targetInOtherProfile = true, targetUnknownPackage = true,
    )

    @Test fun every_key_the_phone_sends_has_words_on_the_page() {
        val sent = health.flags().split(',').map { it.substringBefore('=') }
        assertEquals(sent.toSet(), HeartbeatFlags.KEYS.toSet())
        val page = File("src/main/java/app/sabbaq/ui/admin/AdminDriversSection.kt").readText()
        val names = page.substring(page.indexOf("private fun FlagsRow("), page.indexOf("FlowRow(", page.indexOf("private fun FlagsRow(")))
        sent.forEach { assertTrue("\"$it\" has a label", "\"$it\" to" in names) }
    }

    @Test fun a_restriction_switched_on_is_a_problem() {
        listOf("bg", "pwr", "oth", "unk").forEach { assertFalse(it, HeartbeatFlags.good(it, true)) }
        assertTrue(HeartbeatFlags.good("a11y", true))
        assertEquals("a key from a newer phone is still listed", "zzz", HeartbeatFlags.ordered(mapOf("zzz" to true, "a11y" to false)).last().first)
    }
}

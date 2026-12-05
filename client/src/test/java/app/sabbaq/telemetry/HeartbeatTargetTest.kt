package app.sabbaq.telemetry

import app.sabbaq.core.DeviceHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review infra #10: the heartbeat looked at Jeeny only, so a Petra- or Bolt-only driver always reported
 * target_not_installed, ranked above signed-out, offline and licence: the real cause never reached support.
 */
class HeartbeatTargetTest {
    private fun health(targetInstalled: Boolean, signedIn: Boolean) = DeviceHealth(
        accessibilityEnabled = true, serviceConnected = true, monitoringActive = true, disclosureAccepted = true,
        signedIn = signedIn, licenseValid = true, targetInstalled = targetInstalled, batteryUnrestricted = true,
        backgroundRestricted = false, notificationsEnabled = true, powerSaveMode = false, networkAvailable = true,
    )

    @Test fun a_petra_only_driver_reports_the_real_cause() {
        val target = TelemetryRepository.targetPresence(readable = setOf("petra"), otherProfile = emptySet(), unknownPackage = emptySet())
        assertTrue(target.installed)
        assertEquals("petra", target.provider)
        assertEquals("signed_out", health(target.installed, signedIn = false).primaryIssue())
    }

    @Test fun jeeny_first_and_nothing_read_stays_as_before() {
        assertEquals("jeeny", TelemetryRepository.targetPresence(setOf("bolt", "jeeny"), emptySet(), emptySet()).provider)
        val none = TelemetryRepository.targetPresence(emptySet(), setOf("bolt"), emptySet())
        assertFalse(none.installed)
        assertTrue("another profile's Bolt is named", none.otherProfile)
        assertEquals("jeeny", none.provider)
        assertFalse("a readable app hides nothing behind another profile",
            TelemetryRepository.targetPresence(setOf("petra"), setOf("jeeny"), emptySet()).otherProfile)
    }
}

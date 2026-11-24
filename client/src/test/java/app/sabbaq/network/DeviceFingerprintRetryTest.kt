package app.sabbaq.network

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Review infra #7: «attempted» was set before the read and any MediaDrm exception counted as «no id», so one busy
 * moment left the phone without a fingerprint for the whole run. A passing failure is tried again (three times a run,
 * a minute apart); only a fixed answer (no Widevine, no unique id) stops the asking.
 */
class DeviceFingerprintRetryTest {
    private var now = 0L

    @After fun reset() {
        DeviceFingerprint.resetForTest()
        DeviceFingerprint.reader = { DeviceFingerprint.Read.Absent }
    }

    @Test fun a_busy_drm_is_asked_again_a_minute_later() = runBlocking {
        DeviceFingerprint.resetForTest()
        DeviceFingerprint.clockMs = { now }
        val answers = ArrayDeque(listOf(DeviceFingerprint.Read.Transient, DeviceFingerprint.Read.Found(byteArrayOf(1, 2, 3))))
        var reads = 0
        DeviceFingerprint.reader = { reads++; answers.removeFirst() }
        assertNull(DeviceFingerprint.current())
        now = 30_000
        assertNull("not before the gap", DeviceFingerprint.current())
        assertEquals(1, reads)
        now = 61_000
        assertEquals(DeviceFingerprint.digest(byteArrayOf(1, 2, 3)), DeviceFingerprint.current())
        assertEquals(DeviceFingerprint.digest(byteArrayOf(1, 2, 3)), DeviceFingerprint.current())
        assertEquals("cached after success", 2, reads)
    }

    @Test fun a_phone_without_the_id_is_asked_once_and_a_failing_one_three_times() = runBlocking {
        DeviceFingerprint.resetForTest()
        DeviceFingerprint.clockMs = { now }
        var reads = 0
        DeviceFingerprint.reader = { reads++; DeviceFingerprint.Read.Absent }
        repeat(5) { now += 120_000; DeviceFingerprint.current() }
        assertEquals(1, reads)
        DeviceFingerprint.resetForTest()
        reads = 0
        DeviceFingerprint.reader = { reads++; throw IllegalStateException("busy") }
        repeat(5) { now += 120_000; DeviceFingerprint.current() }
        assertEquals(3, reads)
    }
}

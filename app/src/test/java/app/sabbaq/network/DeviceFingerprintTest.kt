package app.sabbaq.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceFingerprintTest {
    @Test fun the_digest_is_what_the_server_accepts() {
        assertTrue(Regex("^[0-9a-f]{64}$").matches(DeviceFingerprint.digest(byteArrayOf(1, 2, 3))))
    }

    @Test fun one_phone_one_digest_and_the_raw_id_is_not_a_plain_hash() {
        val id = byteArrayOf(9, 8, 7, 6)
        assertEquals(DeviceFingerprint.digest(id), DeviceFingerprint.digest(id.copyOf()))
        assertNotEquals(DeviceFingerprint.digest(id), DeviceFingerprint.digest(byteArrayOf(9, 8, 7, 5)))
        val plain = java.security.MessageDigest.getInstance("SHA-256").digest(id).joinToString("") { "%02x".format(it) }
        assertNotEquals(plain, DeviceFingerprint.digest(id))
    }
}

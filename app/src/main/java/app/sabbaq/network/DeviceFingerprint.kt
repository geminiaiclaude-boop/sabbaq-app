package app.sabbaq.network

import android.media.MediaDrm
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A second identifier for "one free trial per phone" (0040). The Android id changes with a factory
 * reset and with the signing key; the DRM id of the phone's hardware does not change with either on
 * most phones. Only a one-way digest ever leaves the phone. A phone with no DRM reports nothing and
 * is not refused anything for it.
 */
internal object DeviceFingerprint {
    private val WIDEVINE = UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")

    @Volatile private var cached: String? = null
    // Opening MediaDrm is heavy, and licence checks are frequent: a phone without the id is asked once a run.
    @Volatile private var attempted = false

    /** The digest, or null when the phone has no readable DRM id. Reading it is slow: never on the main thread. */
    suspend fun current(): String? {
        cached?.let { return it }
        if (attempted) return null
        attempted = true
        return withContext(Dispatchers.IO) { read()?.let(::digest)?.also { cached = it } }
    }

    private fun read(): ByteArray? {
        val drm = runCatching { MediaDrm(WIDEVINE) }.getOrNull() ?: return null
        return try {
            runCatching { drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID) }.getOrNull()?.takeIf { it.isNotEmpty() }
        } finally {
            runCatching { drm.release() }
        }
    }

    fun digest(id: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest("sabbaq-phone:".toByteArray(Charsets.UTF_8) + id)
        .joinToString("") { "%02x".format(it) }
}

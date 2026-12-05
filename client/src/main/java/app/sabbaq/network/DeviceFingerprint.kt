package app.sabbaq.network

import kotlinx.coroutines.sync.withLock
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
    // Opening MediaDrm is heavy and licence checks are frequent: a phone without the id (no Widevine, no unique id)
    // is asked once a run. A passing failure (DRM busy or resetting) is not that answer: it may be tried again, at
    // most [MAX_TRIES] times a run, a minute apart; before, one unlucky read left the phone with no fingerprint
    // for the whole run.
    @Volatile private var settled = false
    @Volatile private var tries = 0
    @Volatile private var lastTryMs = 0L
    private const val MAX_TRIES = 3
    private const val RETRY_GAP_MS = 60_000L

    /** What one read of the DRM id gave. */
    internal sealed interface Read {
        class Found(val id: ByteArray) : Read
        /** The phone has no such id: asking again this run cannot help. */
        object Absent : Read
        /** The DRM was busy or failed for a moment. */
        object Transient : Read
    }

    internal var reader: () -> Read = ::readDrm
    internal var clockMs: () -> Long = { System.nanoTime() / 1_000_000L }

    /** The digest, or null when the phone has no readable DRM id. Reading it is slow: never on the main thread. */
    suspend fun current(): String? {
        cached?.let { return it }
        // A caller arriving while the first read runs waits for it, not a null (audit A4-17): one read at a time.
        return readMutex.withLock {
            cached?.let { return@withLock it }
            if (!due()) return@withLock null
            withContext(Dispatchers.IO) { attempt() }
        }
    }

    private val readMutex = kotlinx.coroutines.sync.Mutex()

    private fun due(): Boolean = synchronized(this) {
        if (settled || tries >= MAX_TRIES) return false
        val now = clockMs()
        if (tries > 0 && now - lastTryMs < RETRY_GAP_MS) return false
        tries += 1
        lastTryMs = now
        true
    }

    private fun attempt(): String? = when (val read = runCatching { reader() }.getOrDefault(Read.Transient)) {
        is Read.Found -> digest(read.id).also { cached = it; settled = true }
        Read.Absent -> { settled = true; null }
        Read.Transient -> null
    }

    /** Test seam: forget this run's answers. */
    internal fun resetForTest() = synchronized(this) { cached = null; settled = false; tries = 0; lastTryMs = 0L }

    private fun readDrm(): Read {
        val drm = try {
            MediaDrm(WIDEVINE)
        } catch (_: android.media.UnsupportedSchemeException) {
            return Read.Absent
        } catch (_: Exception) {
            return Read.Transient
        }
        return try {
            val id = drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
            if (id.isEmpty()) Read.Absent else Read.Found(id)
        } catch (_: IllegalArgumentException) {
            // The property is not supported on this phone: a fixed answer.
            Read.Absent
        } catch (_: Exception) {
            Read.Transient
        } finally {
            runCatching { if (android.os.Build.VERSION.SDK_INT >= 28) drm.close() else @Suppress("DEPRECATION") drm.release() }
        }
    }

    fun digest(id: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest("sabbaq-phone:".toByteArray(Charsets.UTF_8) + id)
        .joinToString("") { "%02x".format(it) }
}

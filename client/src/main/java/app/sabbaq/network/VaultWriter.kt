package app.sabbaq.network

/**
 * The one way the saved session is written. Supabase rotates the refresh token on every renewal, so the vault must
 * always end holding the newest one: every write reads the current token inside one lock (a writer that read an older
 * token can never commit after a newer one), a failed write is remembered and retried on the next renewal or licence
 * tick instead of being dropped, and a wipe takes the same lock so no write in flight brings a signed-out session back.
 */
internal class VaultWriter(
    private val store: (refreshToken: String, deviceId: String) -> Boolean,
    private val wipe: () -> Unit,
) {
    private val lock = Any()
    private var pendingDevice: String? = null

    /** A write failed and has not been retried successfully yet. */
    val dirty: Boolean get() = synchronized(lock) { pendingDevice != null }

    /**
     * Saves [current] (read under the lock) with [deviceId]. True when the vault now holds it; nothing to save (signed
     * out meanwhile) is true as well, since there is nothing left to persist.
     */
    fun save(current: () -> String?, deviceId: String): Boolean = synchronized(lock) {
        val token = current()
        if (token == null) {
            pendingDevice = null
            return@synchronized true
        }
        val ok = runCatching { store(token, deviceId) }.getOrDefault(false)
        pendingDevice = if (ok) null else deviceId
        ok
    }

    /** Writes again after a failed save; a no-op when nothing is pending. */
    fun retry(current: () -> String?): Boolean = synchronized(lock) {
        val device = pendingDevice ?: return@synchronized true
        save(current, device)
    }

    /** Wipes the saved session; a pending retry is dropped with it. */
    fun clear() = synchronized(lock) {
        pendingDevice = null
        runCatching { wipe() }
        Unit
    }
}

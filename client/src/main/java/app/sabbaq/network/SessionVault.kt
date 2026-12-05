package app.sabbaq.network

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps the signed-in session across process death and reboots, so monitoring can resume
 * on its own. Only the refresh token and the bound device id are stored, encrypted with an
 * AES-GCM key that never leaves the Android Keystore; the short-lived access token stays in
 * memory. Backups are disabled for the app, and signing out or deleting the account wipes it.
 */
internal object SessionVault {
    private const val PREFS = "sabbaq_session_vault"
    private const val KEY_ALIAS = "sabbaq_session_v1"
    private const val FIELD = "sealed"
    private const val SEPARATOR = '\n'

    data class Saved(val refreshToken: String, val deviceId: String)

    fun save(context: Context, refreshToken: String, deviceId: String): Boolean = runCatching {
        require(SEPARATOR !in refreshToken && SEPARATOR !in deviceId)
        val sealed = try {
            seal(refreshToken, deviceId)
        } catch (e: Exception) {
            // A key the Keystore can no longer use is deleted and made again once (audit 03 H-03): kept, every save
            // failed with it until the app's data was wiped, and the driver was signed out at every restart.
            if (!deadKey(e)) throw e
            dropKey()
            seal(refreshToken, deviceId)
        }
        prefs(context).edit().putString(FIELD, Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()
    }.getOrDefault(false)

    private fun seal(refreshToken: String, deviceId: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return cipher.iv + cipher.doFinal("$refreshToken$SEPARATOR$deviceId".toByteArray(Charsets.UTF_8))
    }

    /** The key itself is gone for good: invalidated by the system or unreadable from the Keystore. */
    internal fun deadKey(e: Throwable): Boolean = e is android.security.keystore.KeyPermanentlyInvalidatedException ||
        e is java.security.UnrecoverableKeyException || e.cause is java.security.UnrecoverableKeyException

    /** Deletes the key, so the next save makes a new one; what it sealed can never be opened again anyway. */
    @Synchronized
    private fun dropKey() {
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(KEY_ALIAS) }
    }

    fun load(context: Context): Saved? = runCatching {
        val sealed = Base64.decode(prefs(context).getString(FIELD, null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12))
        }
        val plain = String(cipher.doFinal(sealed, 12, sealed.size - 12), Charsets.UTF_8)
        val parts = plain.split(SEPARATOR)
        // A record that opens but is not ours is no session: cleared, as a tampered one is (audit A4-26).
        if (parts.size != 2 || parts.any { it.isBlank() }) { clear(context); null } else Saved(parts[0], parts[1])
    }.getOrElse { error ->
        // A key invalidated by the system (e.g. lock-screen reset) or tampered data can never be
        // opened again: start clean. Any other failure (a Keystore that is still starting right
        // after boot) is transient; wiping then would sign the driver out on every unlucky reboot.
        if (error is javax.crypto.AEADBadTagException || deadKey(error) || error is IllegalArgumentException) {
            clear(context)
            // The dead key goes with the record it sealed (audit 03 H-03), so the sign-in that follows can save again.
            if (deadKey(error)) dropKey()
            null
        } else {
            throw VaultUnavailableException(error)
        }
    }

    /** The vault exists but could not be opened right now; the caller should retry, not sign out. */
    class VaultUnavailableException(cause: Throwable) : Exception("session vault temporarily unavailable", cause)

    fun exists(context: Context): Boolean = runCatching { prefs(context).contains(FIELD) }.getOrDefault(false)

    fun clear(context: Context) {
        runCatching { prefs(context).edit().remove(FIELD).commit() }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // One at a time: two first calls at once each made a key under the one alias, and the second replaced the key the
    // first had just encrypted with (audit A4-10).
    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}

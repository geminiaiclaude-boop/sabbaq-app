package app.sabbaq.core.engine.remote

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Whether an engine package may run (docs/REMOTE_ENGINE_CODE.md). The app runs remote code only when the file's
 * SHA-256 is the one the policy names AND the publisher's private key (ECDSA P-256), whose public half is built into the
 * app, signed [message]: the package's version, boundary, mode (shadow or live) and SHA-256 together. The private key lives outside the server
 * and the repository, so a server that is broken into still cannot send code to the drivers' phones, cannot relabel a
 * package's version, cannot turn a package signed for «shadow» into «live» or back (audit A2-02), and (with the
 * phone's floor in [rollback]) cannot send an older signed package back.
 */
object EngineCodeSignature {
    /** What the publisher signs; scripts/engine_js/publish_engine.py writes the same bytes. */
    fun message(version: Int, api: Int, mode: String, sha256Hex: String): ByteArray =
        "sabbaq-engine-code|v=$version|api=$api|mode=$mode|sha256=${sha256Hex.lowercase()}".toByteArray(Charsets.US_ASCII)

    /** Null when [bytes] are the package [sha256Hex] names and [sigB64] signs its [message] with [publicKeyB64]; else why not. */
    fun problem(bytes: ByteArray, version: Int, api: Int, mode: String, sha256Hex: String, sigB64: String, publicKeyB64: String): String? =
        problemOfDigest(sha256(bytes), version, api, mode, sha256Hex, sigB64, publicKeyB64)

    /**
     * [problem] for a package whose SHA-256 was taken while it streamed to a file ([actualSha256Hex]), so that no copy
     * of its megabytes is held to check it (audit 10 UPG-08).
     *
     * [publicKeyB64] may list several keys, comma-separated (audit 10 UPG-09): this is the drivers' last app update, so
     * a second key built in now is the only way the package could still be signed after the first is lost or must be
     * replaced. Any one of them signing is enough; each is a P-256 key or it is not used.
     */
    fun problemOfDigest(actualSha256Hex: String, version: Int, api: Int, mode: String, sha256Hex: String, sigB64: String,
                        publicKeyB64: String): String? {
        val keys = publicKeyB64.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (keys.isEmpty()) return "no_key"
        val actual = actualSha256Hex.lowercase()
        if (actual != sha256Hex.lowercase()) return "sha256"
        val signature = runCatching { Base64.getDecoder().decode(sigB64) }.getOrNull() ?: return "signature"
        val signed = keys.any { k ->
            runCatching {
                val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(k)))
                // A key of another curve or size is never one of the publisher's.
                if ((key as? java.security.interfaces.ECPublicKey)?.params?.curve?.field?.fieldSize != 256) return@runCatching false
                val verifier = Signature.getInstance("SHA256withECDSA")
                verifier.initVerify(key)
                verifier.update(message(version, api, mode, actual))
                verifier.verify(signature)
            }.getOrDefault(false)
        }
        return if (signed) null else "signature"
    }

    /** The SHA-256 of [bytes], lowercase hex. */
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /**
     * "rollback" when [version] is below the highest package this phone has already run ([floor]); a bad package is
     * replaced by publishing the earlier code again under a new, higher version, never by sending an old one back.
     */
    fun rollback(version: Int, floor: Int): String? = if (version < floor) "rollback" else null
}

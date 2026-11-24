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
    fun problem(bytes: ByteArray, version: Int, api: Int, mode: String, sha256Hex: String, sigB64: String, publicKeyB64: String): String? {
        if (publicKeyB64.isBlank()) return "no_key"
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (actual != sha256Hex.lowercase()) return "sha256"
        return runCatching {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyB64)))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(key)
            verifier.update(message(version, api, mode, actual))
            if (verifier.verify(Base64.getDecoder().decode(sigB64))) null else "signature"
        }.getOrElse { "signature" }
    }

    /**
     * "rollback" when [version] is below the highest package this phone has already run ([floor]); a bad package is
     * replaced by publishing the earlier code again under a new, higher version, never by sending an old one back.
     */
    fun rollback(version: Int, floor: Int): String? = if (version < floor) "rollback" else null
}

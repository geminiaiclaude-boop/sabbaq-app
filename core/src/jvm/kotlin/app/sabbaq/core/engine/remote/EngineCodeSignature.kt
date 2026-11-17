package app.sabbaq.core.engine.remote

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Whether an engine package may run (docs/REMOTE_ENGINE_CODE.md). The app runs remote code only when the file's
 * SHA-256 is the one the policy names AND that SHA-256 is signed by the publisher's private key (ECDSA P-256), whose
 * public half is built into the app. The private key lives outside the server and the repository, so a server that is
 * broken into still cannot send code to the drivers' phones.
 */
object EngineCodeSignature {
    /** Null when [bytes] are the package [sha256Hex] names and [sigB64] signs it with [publicKeyB64]; else why not. */
    fun problem(bytes: ByteArray, sha256Hex: String, sigB64: String, publicKeyB64: String): String? {
        if (publicKeyB64.isBlank()) return "no_key"
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (actual != sha256Hex.lowercase()) return "sha256"
        return runCatching {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyB64)))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(key)
            verifier.update(actual.toByteArray(Charsets.US_ASCII))
            if (verifier.verify(Base64.getDecoder().decode(sigB64))) null else "signature"
        }.getOrElse { "signature" }
    }
}

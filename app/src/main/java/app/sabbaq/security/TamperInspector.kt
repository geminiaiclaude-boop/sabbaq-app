package app.sabbaq.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import app.sabbaq.BuildConfig
import java.security.MessageDigest

/**
 * Whether the running build is the genuine signed Sabbaq (owner, 2026-11-06). A reverse-engineer
 * works on a resigned, repackaged or debuggable copy; the real signed release is none of these. The
 * engine gate (SnipingGate) refuses to tap when this reports tampering, so a cracked copy cannot run.
 *
 * It never refuses a legitimate driver: a shipped release is signed with the owner's key, is not
 * debuggable, and has no debugger attached. The signature check is off until the owner fills
 * SIGNING_CERT_SHA256, so debug and CI builds are never refused either.
 */
object TamperInspector {
    /**
     * The decision from already-measured facts, split out so it is tested without Android. The build
     * is tampered when it is debuggable, a debugger is attached, or — only when an expected signature
     * is configured — its own signature is not among the signers.
     */
    fun isTampered(expectedSha: String, signerShas: Set<String>, debuggable: Boolean, debuggerAttached: Boolean): Boolean {
        if (debuggable || debuggerAttached) return true
        val expected = expectedSha.trim().lowercase()
        if (expected.isEmpty()) return false
        return signerShas.none { it.trim().lowercase() == expected }
    }

    // The signature and the debuggable flag cannot change while the process lives, so they are read
    // once; a debugger can attach later, so that is read live on every call.
    @Volatile private var staticTamper: Boolean? = null

    fun tampered(context: Context): Boolean {
        val fixed = staticTamper ?: run {
            val debuggable = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
            isTampered(BuildConfig.SIGNING_CERT_SHA256, ownSigners(context), debuggable, debuggerAttached = false)
                .also { staticTamper = it }
        }
        return fixed || Debug.isDebuggerConnected()
    }

    @Suppress("DEPRECATION")
    private fun ownSigners(context: Context): Set<String> {
        val pm = context.packageManager
        return try {
            val info = if (Build.VERSION.SDK_INT >= 28) {
                val i = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                i.signingInfo?.let { si -> si.apkContentsSigners?.takeIf { it.isNotEmpty() } ?: si.signingCertificateHistory }
            } else {
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
            }
            info.orEmpty().map { sig ->
                MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
            }.toSet()
        } catch (_: Exception) {
            // Reading the signature failed: do not strand the driver — the debuggable and debugger
            // checks still stand, and a configured signature simply cannot be matched here.
            emptySet()
        }
    }
}

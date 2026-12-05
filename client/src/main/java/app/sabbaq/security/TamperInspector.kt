package app.sabbaq.security

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import app.sabbaq.BuildConfig
import java.security.MessageDigest

/**
 * Whether the running build is the genuine signed Sabbaq (owner, 2026-11-06). A reverse-engineer
 * works on a resigned, repackaged or debuggable copy; the real signed release is none of these. The
 * engine gate (SnipingGate) refuses to tap when this reports tampering.
 *
 * It never refuses a legitimate driver. SIGNING_CERT_SHA256 lists every genuine certificate, so an
 * APK signed with the owner's key and a copy Google Play signed with its own both pass, and the
 * release build fails if its key is not listed. Sabbaq's own debug builds are never refused, and a
 * signature that could not be read is treated as unknown, not as tampered.
 */
object TamperInspector {
    /**
     * The decision from already-measured facts, split out so it is tested without Android.
     * [allowedShas] is a comma-separated list; [signerShas] is null when the signers could not be read.
     */
    fun isTampered(
        allowedShas: String,
        signerShas: Set<String>?,
        debuggable: Boolean,
        debuggerAttached: Boolean,
        debugBuild: Boolean = false,
    ): Boolean {
        if (debugBuild) return false
        if (debuggable || debuggerAttached) return true
        val allowed = allowedShas.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (allowed.isEmpty() || signerShas == null) return false
        return signerShas.none { it.trim().lowercase() in allowed }
    }

    // The signature and the debuggable flag cannot change while the process lives, so they are read
    // once; a debugger can attach later, so that is read live on every call. A failed read is not
    // kept, so it is measured again at the next offer.
    @Volatile private var staticTamper: Boolean? = null

    fun tampered(context: Context): Boolean {
        val fixed = staticTamper ?: run {
            val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            val signers = ownSigners(context)
            isTampered(BuildConfig.SIGNING_CERT_SHA256, signers, debuggable, debuggerAttached = false, debugBuild = BuildConfig.DEBUG)
                .also { if (signers != null) staticTamper = it }
        }
        // A debugger attached, or one the process waits for (audit 03 N-01: only the first was asked).
        return fixed || (!BuildConfig.DEBUG && (Debug.isDebuggerConnected() || Debug.waitingForDebugger()))
    }

    /** Reads the signature ahead of the first offer, so that offer's tap does not wait for it. */
    fun warmUp(context: Context) {
        // Once read, nothing is left to warm (audit 03 N-01: every service connection started another thread).
        if (staticTamper != null) return
        val appContext = context.applicationContext
        Thread({
            runCatching { tampered(appContext) }
            // A process tracer (ptrace) on Sabbaq is told to the administration, never a refusal: a rooted phone is no
            // tampering, and no tracer's false positives on the fleet's phones are measured yet (audit 03 N-01).
            tracerPid()?.takeIf { it != 0 }?.let {
                app.sabbaq.telemetry.TelemetryRepository.trace(app.sabbaq.core.TelemetryStage.DEVICE_INFO, "tracer_attached")
            }
        }, "sabbaq-integrity").start()
    }

    /** The TracerPid line of /proc/self/status, or null when it cannot be read. */
    internal fun tracerPid(status: String? = runCatching { java.io.File("/proc/self/status").readText() }.getOrNull()): Int? =
        status?.lineSequence()?.firstOrNull { it.startsWith("TracerPid:") }?.substringAfter(':')?.trim()?.toIntOrNull()

    // The history is included so that a key rotated by Play keeps matching the certificate listed. The installed
    // package's record first, then the APK file itself (audit 03 N-01: one source, and an unreadable one let it pass).
    @Suppress("DEPRECATION")
    private fun ownSigners(context: Context): Set<String>? {
        val pm = context.packageManager
        fun digests(signatures: List<android.content.pm.Signature>) = signatures.map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet().takeIf { it.isNotEmpty() }
        val installed = try {
            if (Build.VERSION.SDK_INT >= 28) {
                val si = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                si?.apkContentsSigners.orEmpty().toList() + si?.signingCertificateHistory.orEmpty().toList()
            } else {
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures.orEmpty().toList()
            }
        } catch (_: Exception) {
            emptyList()
        }
        digests(installed)?.let { return it }
        return try {
            val apk = context.applicationInfo.sourceDir ?: return null
            val archive = if (Build.VERSION.SDK_INT >= 28) {
                pm.getPackageArchiveInfo(apk, PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo?.apkContentsSigners.orEmpty().toList()
            } else {
                pm.getPackageArchiveInfo(apk, PackageManager.GET_SIGNATURES)?.signatures.orEmpty().toList()
            }
            digests(archive)
        } catch (_: Exception) {
            null
        }
    }
}

package app.sabbaq.service

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import app.sabbaq.Settings
import app.sabbaq.core.TelemetryStage
import app.sabbaq.telemetry.TelemetryRepository
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Android or the phone maker's cleaner switched Sabbaq's accessibility service off while the driver still wants it on
 * (production 2026-11-16..22: Transsion phones, 29–43% of their monitoring time). An app cannot turn it back on by
 * itself; a rooted phone that already granted Sabbaq root can, by writing the same secure setting the system screen
 * writes. Only then, never prompting for root here, at most once every two minutes, and the result is recorded.
 * Phones without root are told and reminded (A11yLostAlert) and shown the stopped state (KeeperService).
 */
object A11yRestore {
    private const val MIN_GAP_MS = 2 * 60_000L
    private const val TIMEOUT_MS = 8_000L
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "sabbaq-a11y-restore").apply { isDaemon = true } }
    @Volatile private var lastTryMs = 0L

    /** The enabled-services list with Sabbaq's component added once (the system keeps the others as they are). */
    fun withSabbaq(current: String?, component: String): String {
        val parts = current.orEmpty().split(':').map { it.trim() }.filter { it.isNotEmpty() && !it.equals(component, ignoreCase = true) }
        return (parts + component).joinToString(":")
    }

    /**
     * A setting value is passed to the shell inside single quotes: only the characters of component names joined by «:»
     * (letters, digits, «.», «_», «$», «/»), and «-» and a space, which another maker's service name may carry and which
     * are plain text inside single quotes (Gemini 279 #60: one such name refused the whole list, so the restore never
     * ran). No quote, control character or other shell syntax can reach root (audit A3-01); no entry is ever dropped,
     * since rewriting the list without another app's service would turn that service off.
     */
    internal fun shellSafe(value: String): Boolean = value.isNotEmpty() && value.length <= 4000 && SAFE.matches(value)
    private val SAFE = Regex("^[A-Za-z0-9._\\$/: -]+$")

    fun tryRestore(context: Context) {
        if (!Settings.rootGranted) return
        val now = SystemClock.elapsedRealtime()
        if (lastTryMs != 0L && now - lastTryMs < MIN_GAP_MS) return
        lastTryMs = now
        val app = context.applicationContext
        worker.execute {
            val component = ComponentName(app, SabbaqA11yService::class.java).flattenToString()
            val current = runCatching {
                android.provider.Settings.Secure.getString(app.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            }.getOrNull()
            val list = withSabbaq(current, component)
            if (!shellSafe(list)) { TelemetryRepository.trace(TelemetryStage.PAUSED, "a11y_root_restore_skipped"); return@execute }
            var process: Process? = null
            val ok = runCatching {
                val p = ProcessBuilder("su", "-c",
                    "settings put secure enabled_accessibility_services '$list' && settings put secure accessibility_enabled 1")
                    .redirectErrorStream(true).start()
                process = p
                runCatching { p.outputStream.close() }
                // The output drains on its own thread: read here it blocked until the shell ended, past the timeout, and
                // a hung «su» held this worker for the life of the process (audit A3-01).
                Thread({ runCatching { p.inputStream.use { s -> val buf = ByteArray(4096); while (s.read(buf) >= 0) Unit } } },
                    "sabbaq-a11y-restore-out").apply { isDaemon = true }.start()
                p.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS) && p.exitValue() == 0
            }.getOrDefault(false)
            process?.let { p -> if (runCatching { p.exitValue() }.isFailure) runCatching { p.destroyForcibly() } }
            TelemetryRepository.trace(TelemetryStage.PAUSED, if (ok) "a11y_root_restored" else "a11y_root_restore_failed")
        }
    }
}

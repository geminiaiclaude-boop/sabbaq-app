package app.sabbaq.service.engine

import android.os.SystemClock
import app.sabbaq.core.engine.RootTap
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The reference engine's root path (RootTap): one `su` shell per process, asked once in the
 * background when the engine connects. A phone without root, or a driver who refuses the root
 * prompt, keeps the normal accessibility tap; nothing else changes.
 */
object RootShell {
    private const val TAP_TIMEOUT_MS = 2_000L
    private const val MARK = "__sabbaq_done_"
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "sabbaq-root").apply { isDaemon = true } }
    // One reader thread for the life of the process (not one per tap). A read blocked on a hung
    // shell is released by close(), which destroys the process and closes its streams.
    private val reader = Executors.newSingleThreadExecutor { r -> Thread(r, "sabbaq-root-read").apply { isDaemon = true } }

    @Volatile private var checked = false
    @Volatile var rooted = false
        private set
    private var process: Process? = null
    private var input: OutputStreamWriter? = null
    private var output: BufferedReader? = null
    private var device: String? = null
    private var scannedAtMs = 0L

    /** Opens the root shell once (the root manager may prompt the driver); safe to call on every connect. */
    fun checkAsync() {
        if (checked) return
        worker.execute { if (!checked) { rooted = open(); checked = true } }
    }

    /**
     * Sends one touch through the root shell off the main thread and reports whether it went out;
     * [done] runs on the shell thread. False when there is no root, no touch device, or the shell failed.
     */
    fun tap(x: Int, y: Int, width: Int, height: Int, turbo: Boolean, done: (Boolean) -> Unit) {
        if (!rooted) { done(false); return }
        worker.execute {
            done(runCatching { send(x, y, width, height, turbo) }.getOrDefault(false))
            runCatching { if (rooted && RootTap.scan(device != null, sinceScanMs()) == RootTap.Scan.AFTER_TAP) scan(TAP_TIMEOUT_MS) }
        }
    }

    private fun send(x: Int, y: Int, width: Int, height: Int, turbo: Boolean): Boolean {
        if (RootTap.scan(device != null, sinceScanMs()) == RootTap.Scan.BEFORE_TAP) scan(TAP_TIMEOUT_MS)
        val dev = device ?: return false
        val random = java.util.Random()
        val script = RootTap.commands(dev, x, y, width, height, turbo, uniform = { Math.random() },
            randomInt = { from, until -> from + random.nextInt(until - from) })
        return run(script.joinToString("\n"), TAP_TIMEOUT_MS)?.first == 0
    }

    private fun sinceScanMs(): Long = SystemClock.elapsedRealtime() - scannedAtMs

    /** Reads the device list (RootTap.scan); an answer that names no touch device keeps the one already known. */
    private fun scan(timeoutMs: Long) {
        scannedAtMs = SystemClock.elapsedRealtime()
        run("cat /proc/bus/input/devices", timeoutMs)?.second?.let(RootTap::touchDevice)?.let { device = it }
    }

    private fun open(): Boolean = runCatching {
        // Errors join the output that is read: left unread they fill their pipe and the shell stops answering.
        val p = ProcessBuilder("su").redirectErrorStream(true).start()
        process = p
        input = OutputStreamWriter(p.outputStream)
        output = BufferedReader(InputStreamReader(p.inputStream))
        if (run("id", RootTap.SU_TIMEOUT_MS)?.second?.contains("uid=0") != true) return@runCatching false
        // The touch device is found here, where the long wait meant for the root prompt holds no tap.
        scan(RootTap.SU_TIMEOUT_MS)
        input != null
    }.getOrDefault(false).also { if (!it) close() }

    /** Runs [script] in the shell; the exit code of its last command and its output, or null on timeout or a dead shell. */
    private fun run(script: String, timeoutMs: Long): Pair<Int, String>? {
        val w = input ?: return null
        val r = output ?: return null
        return try {
            w.write("$script\necho $MARK$?\n")
            w.flush()
            val result = reader.submit<Pair<Int, String>?> { readUntilMark(r) }.get(timeoutMs, TimeUnit.MILLISECONDS)
            if (result == null) { close(); rooted = false }
            result
        } catch (_: Exception) {
            // A hung or dead shell is dropped; the next tap falls back to the accessibility tap.
            close(); rooted = false; null
        }
    }

    private fun readUntilMark(r: BufferedReader): Pair<Int, String>? {
        val text = StringBuilder()
        var line = r.readLine()
        while (line != null) {
            if (line.startsWith(MARK)) return (line.removePrefix(MARK).trim().toIntOrNull() ?: 1) to text.toString()
            text.append(line).append('\n')
            line = r.readLine()
        }
        return null
    }

    private fun close() {
        runCatching { process?.destroy() }
        runCatching { input?.close() }
        runCatching { output?.close() }
        process = null; input = null; output = null
    }
}

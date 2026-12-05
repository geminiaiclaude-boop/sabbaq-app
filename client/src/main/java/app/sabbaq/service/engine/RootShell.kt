package app.sabbaq.service.engine

import android.os.SystemClock
import app.sabbaq.core.TelemetryStage
import app.sabbaq.core.engine.RootTap
import app.sabbaq.telemetry.TelemetryRepository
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
    private const val MAX_OUTPUT_CHARS = 256 * 1024
    /** Only a touch device node goes into a root command (RootTap builds it from digits; checked again here). */
    private val DEVICE = Regex("^/dev/input/event[0-9]{1,3}$")
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "sabbaq-root").apply { isDaemon = true } }
    // One reader thread per shell (not one per tap). A read blocked on a hung shell is released by close(), which kills
    // the process and closes its streams; and a reader that still does not return is left behind with its shell, the
    // next shell reading on a new thread (audit A3-01: a stuck reader made every later shell time out).
    @Volatile private var reader = newReader()
    private fun newReader() = Executors.newSingleThreadExecutor { r -> Thread(r, "sabbaq-root-read").apply { isDaemon = true } }

    @Volatile private var checked = false
    @Volatile private var usable = false
    /** Shells lost since the last one that worked, and when the last was lost (elapsed realtime). */
    @Volatile private var losses = 0
    @Volatile private var lostAtMs = 0L

    /**
     * Whether taps go through the root shell. A shell lost to one timeout or a dead process is opened again after a
     * backoff (RootBackoff: 1, 5, then 30 minutes); it stayed closed for the life of the process, untraced.
     */
    val rooted: Boolean
        get() {
            if (!usable && losses > 0 && RootBackoff.due(losses, SystemClock.elapsedRealtime() - lostAtMs)) checkAsync()
            return usable
        }
    private var process: Process? = null
    private var input: OutputStreamWriter? = null
    private var output: BufferedReader? = null
    private var device: String? = null
    @Volatile private var panelText: String? = null
    @Volatile private var panelFor: String? = null
    private var scannedAtMs = 0L
    /** One input event's size for the shell's writer (RootTap.eventSize), read once per shell; null = not known. */
    private var eventSize: Int? = null
    /** Whether the binary write was traced for this shell (once: it is measured, not logged per tap). */
    private var binaryTraced = false

    /** Opens the root shell once (the root manager may prompt the driver); safe to call on every connect. */
    fun checkAsync() {
        if (checked) return
        worker.execute {
            // Several taps may ask while one reopen runs: only one try per backoff step.
            if (checked || (losses > 0 && !RootBackoff.due(losses, SystemClock.elapsedRealtime() - lostAtMs))) return@execute
            val ok = open()
            usable = ok
            checked = true
            // Remembered across restarts: only a phone that granted root has its accessibility service restored by it.
            if (ok) app.sabbaq.Settings.rootGranted = true
            if (ok && losses > 0) {
                losses = 0
                TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, "root_shell_back")
            } else if (!ok && (losses > 0 || app.sabbaq.Settings.rootGranted)) {
                // A first open that failed on a phone that granted root before (the root prompt answered late, a slow
                // shell) is a loss too, tried again on the backoff, not root off for the process (audit H-05). A phone
                // that never granted root is not asked again.
                // The reopen failed (root revoked, the shell gone): the next try waits the next step of the backoff.
                losses++
                lostAtMs = SystemClock.elapsedRealtime()
                checked = false
            }
        }
    }

    /**
     * Sends one touch through the root shell off the main thread and reports whether it went out;
     * [done] runs on the shell thread. False when there is no root, no touch device, or the shell failed.
     */
    fun tap(x: Int, y: Int, width: Int, height: Int, turbo: Boolean, display: RootDisplay, write: String = RootTap.WRITE_SENDEVENT,
            done: (Boolean) -> Unit) {
        if (!usable) { done(false); return }
        worker.execute {
            done(runCatching { send(x, y, width, height, turbo, display, write) }.getOrDefault(false))
            runCatching { if (usable && RootTap.scan(device != null, sinceScanMs()) == RootTap.Scan.AFTER_TAP) scan(TAP_TIMEOUT_MS) }
        }
    }

    private fun send(x: Int, y: Int, width: Int, height: Int, turbo: Boolean, display: RootDisplay, write: String): Boolean {
        if (RootTap.scan(device != null, sinceScanMs()) == RootTap.Scan.BEFORE_TAP) scan(TAP_TIMEOUT_MS)
        val dev = device?.takeIf { DEVICE.matches(it) } ?: return false
        if (panelText == null || panelFor != dev) readPanel(dev, TAP_TIMEOUT_MS)
        // No panel axes read: no root touch (the ladder taps), never display pixels on a panel counting in other units.
        val panel = panelText?.let { RootTap.panel(it, display.width, display.height, display.rotation) } ?: return false
        // The thread's own generator (audit I-05): no new Random for every tap.
        val random = java.util.concurrent.ThreadLocalRandom.current()
        // The binary write (tap.root_write = "binary", audit 09 P0-3): two writes instead of fourteen processes. A panel
        // without slots or a writer of unknown size keeps the reference's lines; a binary write that failed is followed
        // by them in the same tap, and traced once.
        if (write == RootTap.WRITE_BINARY) {
            val binary = RootTap.binaryScript(dev, x, y, width, height, turbo, panel, RootTap.axes(panelText.orEmpty()), eventSize,
                uniform = { random.nextDouble() }, randomInt = { from, until -> from + random.nextInt(until - from) })
            if (binary != null) {
                val ok = run(binary, TAP_TIMEOUT_MS)?.first == 0
                if (!binaryTraced || !ok) {
                    binaryTraced = true
                    TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, if (ok) "root_write:binary:$eventSize" else "root_write:binary_failed")
                }
                if (ok) return true
            } else if (!binaryTraced) {
                binaryTraced = true
                TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, "root_write:sendevent:" + (if (eventSize == null) "size" else "slots"))
            }
        }
        val script = RootTap.commands(dev, x, y, width, height, turbo, panel, uniform = { random.nextDouble() },
            randomInt = { from, until -> from + random.nextInt(until - from) })
        if (script.isEmpty()) return false
        val result = run(script.joinToString("\n"), TAP_TIMEOUT_MS)
        // A shell lost in the middle of the touch left the finger down on the panel (Gemini 279 #110): it is lifted
        // by a separate root command, so the screen does not stay pressed until the next touch.
        if (result == null) releaseFinger(dev)
        return result?.first == 0
    }

    private fun releaseFinger(dev: String) {
        val lines = RootTap.release(dev)
        if (lines.isEmpty()) return
        runCatching {
            val p = ProcessBuilder("su", "-c", lines.joinToString("; ")).redirectErrorStream(true).start()
            if (!p.waitFor(1, TimeUnit.SECONDS)) p.destroyForcibly()
            TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, "root_touch_released")
        }
    }

    private fun sinceScanMs(): Long = SystemClock.elapsedRealtime() - scannedAtMs

    /** Reads the device list (RootTap.scan); an answer that names no touch device keeps the one already known. */
    private fun scan(timeoutMs: Long) {
        scannedAtMs = SystemClock.elapsedRealtime()
        run("cat /proc/bus/input/devices", timeoutMs)?.second?.let(RootTap::touchDevice)?.let { device = it }
        device?.let { if (it != panelFor) readPanel(it, timeoutMs) }
    }

    /** The panel's axis ranges (getevent -lp); a failed read keeps the last good text for the same device. */
    private fun readPanel(dev: String, timeoutMs: Long) {
        if (!DEVICE.matches(dev)) return
        val text = run("getevent -lp $dev", timeoutMs)?.second?.takeIf { "ABS_MT_POSITION_X" in it || " 0035 " in it } ?: return
        panelText = text; panelFor = dev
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
        eventSize = run(RootTap.WRITER_CLASS_SCRIPT, RootTap.SU_TIMEOUT_MS)?.takeIf { it.first == 0 }?.second?.let(RootTap::eventSize)
        binaryTraced = false
        input != null
    }.getOrDefault(false).also { if (!it) close() }

    /** Runs [script] in the shell; the exit code of its last command and its output, or null on timeout or a dead shell. */
    private fun run(script: String, timeoutMs: Long): Pair<Int, String>? {
        val w = input ?: return null
        val r = output ?: return null
        // A mark of its own for each command: a late answer of an earlier one, or the text of a device, is never its end.
        val mark = MARK + java.lang.Long.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextLong()) + "_"
        return try {
            w.write("$script\necho $mark$?\n")
            w.flush()
            val result = reader.submit<Pair<Int, String>?> { readUntilMark(r, mark) }.get(timeoutMs, TimeUnit.MILLISECONDS)
            if (result == null) lost("dead")
            result
        } catch (e: Exception) {
            // A hung or dead shell is dropped; the next tap falls back to the accessibility tap.
            lost(if (e is java.util.concurrent.TimeoutException) "timeout" else "dead"); null
        }
    }

    /** The shell stopped answering: closed, traced, and opened again after the backoff (a shell never opened is not lost). */
    private fun lost(why: String) {
        close()
        val wasUsable = usable
        usable = false
        if (!wasUsable) return
        losses++
        lostAtMs = SystemClock.elapsedRealtime()
        checked = false
        TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, "root_shell_lost:$why")
    }

    private fun readUntilMark(r: BufferedReader, mark: String): Pair<Int, String>? {
        val text = StringBuilder()
        var line = r.readLine()
        while (line != null) {
            if (line.startsWith(mark)) return (line.removePrefix(mark).trim().toIntOrNull() ?: 1) to text.toString()
            // The device list and a panel's axes are a few KB: an answer past this is no answer of ours (audit H-05).
            if (text.length + line.length > MAX_OUTPUT_CHARS) return null
            text.append(line).append('\n')
            line = r.readLine()
        }
        return null
    }

    private fun close() {
        // The process first: writing «exit» to a hung shell whose input pipe is full blocked the shell's only thread for
        // good (audit H-05). Its pipes close with it, and the reader blocked on them returns.
        runCatching { process?.destroyForcibly() }
        runCatching { input?.close() }
        runCatching { output?.close() }
        process = null; input = null; output = null
        // The old reader may still be blocked in the dead shell's read: it goes with it.
        val old = reader
        reader = newReader()
        runCatching { old.shutdownNow() }
    }
}

/** When a lost root shell is opened again: 1 minute after the first loss, 5 after the second, then every 30. */
object RootBackoff {
    fun waitMs(losses: Int): Long = when {
        losses <= 1 -> 60_000L
        losses == 2 -> 5 * 60_000L
        else -> 30 * 60_000L
    }

    fun due(losses: Int, sinceLostMs: Long): Boolean = losses > 0 && sinceLostMs >= waitMs(losses)
}

/** The whole physical screen and its rotation (0..3) at the moment of a root touch. */
data class RootDisplay(val width: Int, val height: Int, val rotation: Int)

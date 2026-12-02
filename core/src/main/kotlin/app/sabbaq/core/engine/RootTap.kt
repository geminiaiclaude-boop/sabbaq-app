package app.sabbaq.core.engine

import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The reference engine's tap on a rooted phone: before the accessibility ladder (and for turbo's
 * blind tap), when a `su` shell opens it writes a whole finger touch straight into the touch
 * screen's input device with `sendevent`, and falls back to the normal tap only if that fails.
 * The device is the first `/proc/bus/input/devices` entry named like a touch panel (not a
 * button or key device) with multi-touch position axes, found when the shell opens and looked for again as [scan] says;
 * its axes ([panel]) turn the display point into the panel's own units and orientation. Every value is a truncated Gaussian
 * redrawn until it falls in range: the point inside the target, the contact size, the hold
 * (turbo N(10, 3) in 5–15 ms, else N(120, 40) in 70–250 ms). Sabbaq rebuilds the same commands.
 */
object RootTap {
    const val RESCAN_MS = 30_000L
    const val SU_TIMEOUT_MS = 20_000L

    /** The click-path method of a touch the shell wrote. */
    const val METHOD = "root"

    /** When the device list is read again around a tap. */
    enum class Scan { NONE, BEFORE_TAP, AFTER_TAP }

    /**
     * The reference reads the device list again before a tap, when no device is known or 30 s passed. Sabbaq keeps
     * that read off the tap's path: a known device is tapped at once and the list is read after the tap, and an
     * unknown one is looked for before the tap at most every [RESCAN_MS], not on every tap.
     */
    fun scan(deviceKnown: Boolean, sinceScanMs: Long): Scan = when {
        sinceScanMs < RESCAN_MS -> Scan.NONE
        deviceKnown -> Scan.AFTER_TAP
        else -> Scan.BEFORE_TAP
    }

    /**
     * What the tap is once the shell answered, which is later than it was asked: the root touch when it went out, no
     * tap when meanwhile the gate closed or the offer stopped being the one waited for, and null for the normal tap
     * to follow.
     */
    fun afterShell(sent: Boolean, gateOpen: Boolean, stillPending: Boolean): String? = when {
        sent -> METHOD
        !gateOpen -> "not_dispatched:gate"
        !stillPending -> "not_dispatched:changed"
        else -> null
    }

    private val TOUCH_WORDS = listOf("touch", "finger", "ts-input", "synaptics", "ft5", "goodix", "atmel", "maxim",
        "cyttsp", "elan", "sec_ts", "samsung", "focal", "fts", "himax", "novatek", "nvt", "ilitek", "_ts")
    private val EVENT = Regex("event(\\d+)")
    // Built once, not on every parse (audit 01 I-2).
    private val BLANK_LINES = Regex("\n\\s*\n")
    private val SPACES = Regex("\\s+")
    private val AXIS = app.sabbaq.core.Platform.concurrentMap<String, Regex>()
    private fun axis(name: String, code: String): Regex = app.sabbaq.core.Platform.locked(AXIS) {
        AXIS.getOrPut("$name|$code") { Regex("(?:$name|\\b$code)\\s*:\\s*value\\s+-?\\d+,\\s*min\\s+(-?\\d+),\\s*max\\s+(-?\\d+)") }
    }
    private const val ABS_MT_POSITION_X = 0x35
    private const val ABS_MT_POSITION_Y = 0x36
    private const val INPUT_PROP_DIRECT = 1

    /**
     * The touch screen's event node from `cat /proc/bus/input/devices`, or null when none looks like one. A device is
     * judged by its own lines: the name (a touch word, and never a button or key device) and its capabilities (the
     * multi-touch position axes the touch is written on). Every real panel lists «B: KEY=» (BTN_TOUCH), so a word
     * looked for in the whole block («key») refused them all and the root tap never ran. With no named panel, the
     * first direct-input device with those axes is the screen.
     */
    fun touchDevice(devices: String): String? {
        var direct: String? = null
        for (block in devices.replace("\r\n", "\n").split(BLANK_LINES)) {
            val lines = block.lines().map { it.trim() }
            val name = lines.firstOrNull { it.startsWith("N: Name=") }?.removePrefix("N: Name=")?.trim('"', ' ')?.lowercase() ?: continue
            if ("button" in name || "key" in name) continue
            if (!bits(lines, "B: ABS=", ABS_MT_POSITION_X, ABS_MT_POSITION_Y)) continue
            val handlers = lines.firstOrNull { it.startsWith("H: Handlers=") } ?: continue
            val id = EVENT.find(handlers)?.groupValues?.get(1) ?: continue
            if (TOUCH_WORDS.any { it in name }) return "/dev/input/event$id"
            if (direct == null && bits(lines, "B: PROP=", INPUT_PROP_DIRECT)) direct = "/dev/input/event$id"
        }
        return direct
    }

    /**
     * Whether the bitmap on the line starting with [prefix] sets every bit in [want]. The kernel prints it as hex words,
     * highest first, each one `long` wide: ABS has 64 bits, so two words mean a 32-bit kernel and one a 64-bit one.
     */
    private val DEVICE_NODE = Regex("^/dev/input/event[0-9]{1,3}$")

    private fun bits(lines: List<String>, prefix: String, vararg want: Int): Boolean {
        val words = lines.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim()?.split(SPACES)
            ?.filter { it.isNotEmpty() } ?: return false
        if (words.isEmpty()) return false
        // Only the low 64 bits are ever asked for: the last two 32-bit words, or the last 64-bit one. A word longer than
        // eight hex digits is a 64-bit one, whatever the count (audit A1-11).
        val wide = words.any { it.length > 8 }
        val low = if (!wide && words.size >= 2) words.takeLast(2) else words.takeLast(1)
        var value = 0UL
        for (w in low) value = (if (low.size == 2) value shl 32 else value) or (w.toULongOrNull(16) ?: return false)
        return want.all { it in 0..63 && ((value shr it) and 1UL) == 1UL }
    }

    /**
     * How a point on the display maps onto the panel's own axes (`getevent -lp`): the panel may count in other units
     * than display pixels and always counts in the screen's natural orientation. The inverse of AOSP's
     * TouchInputMapper (raw axis → display) for each [rotation] (Surface.ROTATION_0..270 as 0..3).
     */
    data class Panel(val xMin: Int, val xMax: Int, val yMin: Int, val yMax: Int, val displayW: Int, val displayH: Int, val rotation: Int) {
        fun map(x: Int, y: Int): Pair<Int, Int> {
            val turned = rotation == 1 || rotation == 3
            val naturalW = (if (turned) displayH else displayW).coerceAtLeast(1)
            val naturalH = (if (turned) displayW else displayH).coerceAtLeast(1)
            val perX = (xMax - xMin + 1).toDouble() / naturalW
            val perY = (yMax - yMin + 1).toDouble() / naturalH
            val (rx, ry) = when (rotation) {
                1 -> (xMax - y * perX) to (yMin + x * perY)
                2 -> (xMax - x * perX) to (yMax - y * perY)
                3 -> (xMin + y * perX) to (yMax - x * perY)
                else -> (xMin + x * perX) to (yMin + y * perY)
            }
            return rx.toInt().coerceIn(xMin, xMax) to ry.toInt().coerceIn(yMin, yMax)
        }
    }

    private fun axis(getevent: String, name: String, code: String): Pair<Int, Int>? =
        axis(name, code).find(getevent)
            ?.let { it.groupValues[1].toIntOrNull()?.let { lo -> it.groupValues[2].toIntOrNull()?.let { hi -> lo to hi } } }
            ?.takeIf { it.second > it.first }

    /**
     * The panel of `getevent -lp <device>` (named or numeric axes) for a display [displayW] × [displayH] at [rotation],
     * or null when its position axes cannot be read: no root touch is then written, since a point in display pixels
     * on a panel with other units lands elsewhere.
     */
    fun panel(getevent: String, displayW: Int, displayH: Int, rotation: Int): Panel? {
        if (displayW <= 0 || displayH <= 0 || rotation !in 0..3) return null
        val x = axis(getevent, "ABS_MT_POSITION_X", "0035") ?: return null
        val y = axis(getevent, "ABS_MT_POSITION_Y", "0036") ?: return null
        return Panel(x.first, x.second, y.first, y.second, displayW, displayH, rotation)
    }

    /** How the root touch is written (tap.root_write, schema 14): the reference's sendevent lines, or one binary write. */
    const val WRITE_SENDEVENT = "sendevent"
    const val WRITE_BINARY = "binary"
    val WRITES = listOf(WRITE_SENDEVENT, WRITE_BINARY)

    /**
     * The panel's optional axes from `getevent -lp`: the multi-touch slots (protocol B), the pressure range, whether it
     * reports contact sizes, and its orientation range. A binary touch writes only what the panel declares.
     */
    data class Axes(val slotMax: Int?, val pressure: Pair<Int, Int>?, val major: Boolean, val minor: Boolean, val orientation: Pair<Int, Int>?)

    fun axes(getevent: String): Axes = Axes(
        slotMax = axisRange(getevent, "ABS_MT_SLOT", "002f")?.second,
        pressure = axisRange(getevent, "ABS_MT_PRESSURE", "003a"),
        major = axisRange(getevent, "ABS_MT_TOUCH_MAJOR", "0030") != null,
        minor = axisRange(getevent, "ABS_MT_TOUCH_MINOR", "0031") != null,
        orientation = axisRange(getevent, "ABS_MT_ORIENTATION", "0034"),
    )

    // A range of one value is an axis too (a slot count of one, an orientation the panel never changes).
    private fun axisRange(getevent: String, name: String, code: String): Pair<Int, Int>? =
        axis(name, code).find(getevent)
            ?.let { it.groupValues[1].toIntOrNull()?.let { lo -> it.groupValues[2].toIntOrNull()?.let { hi -> lo to hi } } }
            ?.takeIf { it.second >= it.first }

    /**
     * The size of one `struct input_event` for the program that writes it, from the 5th byte of its ELF header
     * (`od` output, 1 = 32-bit, 2 = 64-bit): a 32-bit writer's events are 16 bytes, a 64-bit one's 24. Null when
     * unknown: a wrong size makes the kernel read every event shifted, so no binary touch is then written.
     */
    fun eventSize(elfClass: String): Int? = when (elfClass.trim()) {
        "01", "1" -> 16
        "02", "2" -> 24
        else -> null
    }

    /** The script printing the writer's ELF class: `printf` as the shell finds it, or the shell itself if built in. */
    const val WRITER_CLASS_SCRIPT = "p=\$(command -v printf); case \"\$p\" in /*) ;; *) p=/proc/\$\$/exe;; esac; od -An -tx1 -j4 -N1 \"\$p\""

    /** One input event, little-endian (every Android ABI), its time left zero: the kernel stamps written events itself. */
    fun event(type: Int, code: Int, value: Int, size: Int): ByteArray {
        val b = ByteArray(size)
        val at = size - 8
        b[at] = type.toByte(); b[at + 1] = (type shr 8).toByte()
        b[at + 2] = code.toByte(); b[at + 3] = (code shr 8).toByte()
        for (i in 0 until 4) b[at + 4 + i] = (value shr (8 * i)).toByte()
        return b
    }

    /** The bytes as a `printf` format of octal escapes only: no byte is ever read as a format or a shell character. */
    fun printfFormat(bytes: ByteArray): String = buildString(bytes.size * 4) {
        for (byte in bytes) append('\\').append(((byte.toInt() and 0xff) or 0x200).toString(8).substring(1))
    }

    /**
     * The binary form of the same touch (audit 09 P0-3): two writes of whole events instead of fourteen `sendevent`
     * processes, on the panel's highest slot so a finger already on the screen (slot 0) is never moved, with the
     * orientation on ABS_MT_ORIENTATION (52) only when the panel has it (the reference's «3 8» is ABS_WHEEL, which the
     * kernel drops), pressure inside the panel's range, and the finger always lifted after the hold. Null when the panel
     * has no slots (protocol A) or the event size is unknown: the reference's lines are written then.
     */
    fun binaryScript(
        device: String, x: Int, y: Int, width: Int, height: Int, turbo: Boolean, panel: Panel, axes: Axes, eventSize: Int?,
        uniform: () -> Double, randomInt: (Int, Int) -> Int,
    ): String? {
        if (!DEVICE_NODE.matches(device) || eventSize !in setOf(16, 24) || axes.slotMax == null) return null
        val size = eventSize!!
        val sx = max(4f, width * 0.12f).toDouble()
        val sy = max(4f, height * 0.15f).toDouble()
        val px = truncatedGauss(x.toDouble(), sx, max(0.0, x - width / 2.0), x + width / 2.0, uniform).toInt().coerceAtLeast(0)
        val py = truncatedGauss(y.toDouble(), sy, max(0.0, y - height / 2.0), y + height / 2.0, uniform).toInt().coerceAtLeast(0)
        val (tx, ty) = panel.map(px, py)
        val slot = axes.slotMax
        val down = ArrayList<ByteArray>()
        down += event(EV_ABS, ABS_MT_SLOT, slot, size)
        down += event(EV_ABS, ABS_MT_TRACKING_ID, randomInt(1, 65535), size)
        down += event(EV_ABS, ABS_MT_POSITION_X, tx, size)
        down += event(EV_ABS, ABS_MT_POSITION_Y, ty, size)
        val pressure = truncatedGauss(45.0, 12.0, 25.0, 75.0, uniform).toInt()
        axes.pressure?.let { (lo, hi) -> down += event(EV_ABS, ABS_MT_PRESSURE, pressure.coerceIn(maxOf(lo, 1), hi), size) }
        if (axes.major) down += event(EV_ABS, ABS_MT_TOUCH_MAJOR, truncatedGauss(8.0, 2.0, 5.0, 14.0, uniform).toInt(), size)
        if (axes.minor) down += event(EV_ABS, ABS_MT_TOUCH_MINOR, truncatedGauss(6.0, 1.5, 3.0, 11.0, uniform).toInt(), size)
        axes.orientation?.let { (lo, hi) -> down += event(EV_ABS, ABS_MT_ORIENTATION, randomInt(-5, 6).coerceIn(lo, hi), size) }
        down += event(EV_KEY, BTN_TOUCH, 1, size)
        down += event(EV_SYN, SYN_REPORT, 0, size)
        val up = listOf(event(EV_ABS, ABS_MT_SLOT, slot, size), event(EV_ABS, ABS_MT_TRACKING_ID, -1, size),
            event(EV_KEY, BTN_TOUCH, 0, size), event(EV_SYN, SYN_REPORT, 0, size))
        val holdMs = (if (turbo) truncatedGauss(10.0, 3.0, 5.0, 15.0, uniform) else truncatedGauss(120.0, 40.0, 70.0, 250.0, uniform)).toLong()
        val sleep = app.sabbaq.core.Platform.fixed(holdMs / 1000.0, 3)
        fun bytes(list: List<ByteArray>) = list.fold(ByteArray(0)) { a, e -> a + e }
        // The finger is lifted whatever the first write or the hold did: «;», never «&&».
        return "printf '${printfFormat(bytes(down))}' > $device; sleep $sleep; printf '${printfFormat(bytes(up))}' > $device"
    }

    private const val EV_SYN = 0
    private const val EV_KEY = 1
    private const val EV_ABS = 3
    private const val SYN_REPORT = 0
    private const val BTN_TOUCH = 330
    private const val ABS_MT_SLOT = 0x2f
    private const val ABS_MT_TOUCH_MAJOR = 0x30
    private const val ABS_MT_TOUCH_MINOR = 0x31
    private const val ABS_MT_ORIENTATION = 0x34
    private const val ABS_MT_TRACKING_ID = 0x39
    private const val ABS_MT_PRESSURE = 0x3a

    /**
     * `encoder(mean, sigma, lo, hi)`: a Box–Muller sample redrawn until it lies in [lo, hi]. An empty
     * or inverted range (a zero-size target) or a non-positive sigma returns the clamped mean at once,
     * so a degenerate target never spins the redraw loop on the tap path.
     */
    fun truncatedGauss(mean: Double, sigma: Double, lo: Double, hi: Double, uniform: () -> Double): Double {
        if (!(hi > lo) || !(sigma > 0.0)) return mean.coerceIn(minOf(lo, hi), maxOf(lo, hi))
        repeat(10_000) {
            val r1 = uniform().let { if (it <= 0.0) 1.0E-9 else it }
            val r2 = uniform()
            val v = cos(r2 * 2 * kotlin.math.PI) * sqrt(ln(r1) * -2.0) * sigma + mean
            if (v in lo..hi) return v
        }
        return mean.coerceIn(lo, hi)
    }

    /**
     * The shell script for one touch around ([x], [y]), the CENTRE of a [width] × [height] target, in the
     * reference's order: tracking id, position, pressure, touch and width size, orientation, finger
     * down, sync, hold, lighter pressure, finger up, sync. [randomInt] returns a value in [from, until). The point is
     * drawn in display pixels and written in [panel] units.
     */
    /** The finger lifted on [device]: tracking id -1, touch up, sync; nothing for a node that is no touch device. */
    fun release(device: String): List<String> {
        if (!DEVICE_NODE.matches(device)) return emptyList()
        val e = "sendevent $device"
        return listOf("$e 3 57 -1", "$e 1 330 0", "$e 0 2 0", "$e 0 0 0")
    }

    fun commands(
        device: String, x: Int, y: Int, width: Int, height: Int, turbo: Boolean, panel: Panel,
        uniform: () -> Double, randomInt: (Int, Int) -> Int,
    ): List<String> {
        // Only a touch device node goes into a root command, whoever calls (audit A1-11): nothing else is written.
        if (!DEVICE_NODE.matches(device)) return emptyList()
        val sx = max(4f, width * 0.12f).toDouble()
        val sy = max(4f, height * 0.15f).toDouble()
        // A target over the screen's edge is touched in its part on the screen: the panel has no negative positions.
        val px = truncatedGauss(x.toDouble(), sx, max(0.0, x - width / 2.0), x + width / 2.0, uniform).toInt().coerceAtLeast(0)
        val py = truncatedGauss(y.toDouble(), sy, max(0.0, y - height / 2.0), y + height / 2.0, uniform).toInt().coerceAtLeast(0)
        val (tx, ty) = panel.map(px, py)
        val pressure = truncatedGauss(45.0, 12.0, 25.0, 75.0, uniform).toInt()
        val touchMajor = truncatedGauss(8.0, 2.0, 5.0, 14.0, uniform).toInt()
        val touchMinor = truncatedGauss(6.0, 1.5, 3.0, 11.0, uniform).toInt()
        val orientation = randomInt(-5, 6)
        val holdMs = (if (turbo) truncatedGauss(10.0, 3.0, 5.0, 15.0, uniform) else truncatedGauss(120.0, 40.0, 70.0, 250.0, uniform)).toLong()
        val sleep = app.sabbaq.core.Platform.fixed(holdMs / 1000.0, 3)
        val release = max(10, (pressure * 0.3).toInt())
        val e = "sendevent $device"
        return listOf(
            "$e 3 57 ${randomInt(1, 65535)}", "$e 3 53 $tx", "$e 3 54 $ty", "$e 3 58 $pressure",
            // ABS_MT_ORIENTATION is 52 (Gemini 279 #110): the reference's «3 8» is ABS_WHEEL, which a touch panel ignores.
            "$e 3 48 $touchMajor", "$e 3 49 $touchMinor", "$e 3 52 $orientation", "$e 1 330 1", "$e 0 2 0", "$e 0 0 0",
            "sleep $sleep",
            "$e 3 58 $release", "$e 3 57 -1", "$e 1 330 0", "$e 0 2 0", "$e 0 0 0",
        )
    }
}

package app.sabbaq.core.engine

import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The reference engine's tap on a rooted phone: before the accessibility ladder (and for turbo's
 * blind tap), when a `su` shell opens it writes a whole finger touch straight into the touch
 * screen's input device with `sendevent`, and falls back to the normal tap only if that fails.
 * The device is the first `/proc/bus/input/devices` entry named like a touch panel and not a
 * button or key, found when the shell opens and looked for again as [scan] says. Every value is a truncated Gaussian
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
        "cyttsp", "elan", "sec_ts", "samsung", "focal")
    private val EVENT = Regex("event(\\d+)")

    /** The touch screen's event node from `cat /proc/bus/input/devices`, or null when none looks like one. */
    fun touchDevice(devices: String): String? {
        for (block in devices.split("\n\n")) {
            val lower = block.lowercase()
            if (TOUCH_WORDS.none { it in lower } || "button" in lower || "key" in lower) continue
            val handlers = block.lines().firstOrNull { it.startsWith("H: Handlers=") } ?: continue
            val id = EVENT.find(handlers)?.groupValues?.get(1) ?: continue
            return "/dev/input/event$id"
        }
        return null
    }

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
            val v = cos(r2 * 2 * Math.PI) * sqrt(ln(r1) * -2.0) * sigma + mean
            if (v in lo..hi) return v
        }
        return mean.coerceIn(lo, hi)
    }

    /**
     * The shell script for one touch around ([x], [y]), the CENTRE of a [width] × [height] target, in the
     * reference's order: tracking id, position, pressure, touch and width size, orientation, finger
     * down, sync, hold, lighter pressure, finger up, sync. [randomInt] returns a value in [from, until).
     */
    fun commands(
        device: String, x: Int, y: Int, width: Int, height: Int, turbo: Boolean,
        uniform: () -> Double, randomInt: (Int, Int) -> Int,
    ): List<String> {
        val sx = max(4f, width * 0.12f).toDouble()
        val sy = max(4f, height * 0.15f).toDouble()
        // A target over the screen's edge is touched in its part on the screen: the panel has no negative positions.
        val px = truncatedGauss(x.toDouble(), sx, max(0.0, x - width / 2.0), x + width / 2.0, uniform).toInt().coerceAtLeast(0)
        val py = truncatedGauss(y.toDouble(), sy, max(0.0, y - height / 2.0), y + height / 2.0, uniform).toInt().coerceAtLeast(0)
        val pressure = truncatedGauss(45.0, 12.0, 25.0, 75.0, uniform).toInt()
        val touchMajor = truncatedGauss(8.0, 2.0, 5.0, 14.0, uniform).toInt()
        val touchMinor = truncatedGauss(6.0, 1.5, 3.0, 11.0, uniform).toInt()
        val orientation = randomInt(-5, 6)
        val holdMs = (if (turbo) truncatedGauss(10.0, 3.0, 5.0, 15.0, uniform) else truncatedGauss(120.0, 40.0, 70.0, 250.0, uniform)).toLong()
        val sleep = String.format(java.util.Locale.US, "%.3f", holdMs / 1000.0)
        val release = max(10, (pressure * 0.3).toInt())
        val e = "sendevent $device"
        return listOf(
            "$e 3 57 ${randomInt(1, 65535)}", "$e 3 53 $px", "$e 3 54 $py", "$e 3 58 $pressure",
            "$e 3 48 $touchMajor", "$e 3 49 $touchMinor", "$e 3 8 $orientation", "$e 1 330 1", "$e 0 2 0", "$e 0 0 0",
            "sleep $sleep",
            "$e 3 58 $release", "$e 3 57 -1", "$e 1 330 0", "$e 0 2 0", "$e 0 0 0",
        )
    }
}

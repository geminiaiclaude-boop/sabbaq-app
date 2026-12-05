package app.sabbaq.core

/**
 * The remote engine's copy of [Platform] (core/src/jvm/kotlin/app/sabbaq/core/Platform.kt): the same members for
 * the interpreter on the phone (QuickJS), which runs the engine on one thread.
 */
object Platform {
    fun nowMs(): Long = kotlin.js.Date.now().toLong()

    /** One thread: nothing to lock. */
    fun <R> locked(lock: Any, block: () -> R): R = block()

    fun <K : Any, V : Any> concurrentMap(): MutableMap<K, V> = HashMap()

    /** [value] with [digits] decimals and a point, as `%.Nf` writes it (half away from zero, like Java's HALF_UP). */
    fun fixed(value: Double, digits: Int): String {
        // Never fewer than none (Gemini 279 #128): a negative count threw in padEnd and take.
        val places = digits.coerceAtLeast(0)
        if (value.isNaN()) return "NaN"
        if (value.isInfinite()) return if (value > 0) "Infinity" else "-Infinity"
        // As Java rounds: the shortest decimal of the double, half up (audit A2-17: toFixed rounds the binary value, so
        // 1.005 was «1.00» here and «1.01» on the phone), and −0 keeps its sign.
        val negative = value < 0.0 || (value == 0.0 && 1.0 / value < 0.0)
        val written = js("String")(kotlin.math.abs(value)) as String
        // A tiny or huge number is written with an exponent («5e-7»): written out in plain decimals first, so it rounds
        // as Java does (audit 10 UPG-14: toFixed rounded its binary value, «0.000000» where the phone wrote «0.000001»).
        val shortest = if (written.contains('e')) plainDecimal(written) else written
        val point = shortest.indexOf('.')
        val whole = if (point < 0) shortest else shortest.substring(0, point)
        val frac = if (point < 0) "" else shortest.substring(point + 1)
        val placesOut = StringBuilder(whole + frac.padEnd(places, '0').take(places))
        if (frac.length > places && frac[places] >= '5') {
            var i = placesOut.length - 1
            while (i >= 0) {
                if (placesOut[i] == '9') { placesOut[i] = '0'; i-- } else { placesOut[i] = placesOut[i] + 1; break }
            }
            if (i < 0) placesOut.insert(0, '1')
        }
        val wholeLen = placesOut.length - places
        val text = if (places == 0) placesOut.toString() else placesOut.substring(0, wholeLen) + "." + placesOut.substring(wholeLen)
        return if (negative) "-$text" else text
    }

    /** «d.ddde±N» written without its exponent: the same digits, the point moved. */
    private fun plainDecimal(written: String): String {
        val mantissa = written.substringBefore('e')
        val exponent = written.substringAfter('e').toInt()
        val digits = mantissa.replace(".", "")
        val point = (if (mantissa.contains('.')) mantissa.indexOf('.') else mantissa.length) + exponent
        return when {
            point <= 0 -> "0." + "0".repeat(-point) + digits
            point >= digits.length -> digits + "0".repeat(point - digits.length)
            else -> digits.substring(0, point) + "." + digits.substring(point)
        }
    }

    fun urlEncode(text: String): String {
        // A lone surrogate (an emoji cut in two) made encodeURIComponent throw; Java's encoder writes «?» for it (A2-17).
        val clean = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> { clean.append(c).append(text[i + 1]); i++ }
                c.isSurrogate() -> clean.append('?')
                else -> clean.append(c)
            }
            i++
        }
        return (js("encodeURIComponent")(clean.toString()) as String).replace("%20", "+").replace("!", "%21").replace("'", "%27")
            .replace("(", "%28").replace(")", "%29").replace("~", "%7E")
    }
}

/** A read's «stop now» flag; the interpreter's engine runs on one thread. */
class AbortFlag(initial: Boolean = false) {
    private var value = initial
    fun get(): Boolean = value
    fun set(stop: Boolean) { value = stop }
}

/** In the interpreter, one thread: nothing to synchronize. */
@Target(AnnotationTarget.FUNCTION)
annotation class Synced
@Target(AnnotationTarget.FIELD, AnnotationTarget.PROPERTY)
annotation class Shared

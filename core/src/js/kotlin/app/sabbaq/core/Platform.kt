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
        if (value.isNaN()) return "NaN"
        if (value.isInfinite()) return if (value > 0) "Infinity" else "-Infinity"
        return value.asDynamic().toFixed(digits) as String
    }

    fun urlEncode(text: String): String =
        (js("encodeURIComponent")(text) as String).replace("%20", "+").replace("!", "%21").replace("'", "%27")
            .replace("(", "%28").replace(")", "%29").replace("~", "%7E")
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

package app.sabbaq.core

/**
 * What the engine needs from the place it runs: on the phone, the JVM. The interpreter's copy is
 * core/src/js/kotlin/app/sabbaq/core/Platform.kt with the same members; the engine itself (core/src/main) uses only
 * these and the Kotlin standard library, so the same code runs built in and as the remote engine.
 */
object Platform {
    fun nowMs(): Long = System.currentTimeMillis()

    /** [block] under [lock]: the phone reads screens on more than one thread. */
    fun <R> locked(lock: Any, block: () -> R): R = synchronized(lock) { block() }

    /** A map several threads read and write. */
    fun <K : Any, V : Any> concurrentMap(): MutableMap<K, V> = java.util.concurrent.ConcurrentHashMap()

    /** [value] with [digits] decimals, a point as separator whatever the phone's language (`%.Nf`, Locale.ROOT). */
    fun fixed(value: Double, digits: Int): String = String.format(java.util.Locale.ROOT, "%.${digits.coerceAtLeast(0)}f", value)

    fun urlEncode(text: String): String = java.net.URLEncoder.encode(text, "UTF-8")
}

/** A read's «stop now» flag, set from another thread. */
class AbortFlag(initial: Boolean = false) {
    @Volatile private var value = initial
    fun get(): Boolean = value
    fun set(stop: Boolean) { value = stop }
}

/** On the phone: the JVM's own synchronized and volatile. */
typealias Synced = kotlin.jvm.Synchronized
typealias Shared = kotlin.jvm.Volatile

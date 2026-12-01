package app.sabbaq.core.engine

/**
 * Another accessibility service that taps too (audit 33-06): two services reading and tapping the same ride app double
 * the read time and cancel each other's gestures. One counts only when every objective condition holds: not Sabbaq,
 * not a system app, not declared an accessibility tool (TalkBack, Switch Access), able to perform gestures, and
 * watching every app or one of the ride apps Sabbaq watches. No package is named anywhere.
 */
object CoexistencePolicy {
    data class Service(val pkg: String, val system: Boolean, val tool: Boolean, val gestures: Boolean, val watched: Set<String>?)

    fun contending(services: List<Service>, self: String, sabbaqWatched: Set<String>): Int = services.count { s ->
        s.pkg != self && !s.system && !s.tool && s.gestures && (s.watched.isNullOrEmpty() || s.watched.any { it in sabbaqWatched })
    }
}

/**
 * The last [CAPACITY] taps' speed, from the offer read to the tap sent (audit 33-06): the median shown to the driver,
 * measured on this phone only; nothing when fewer than [MIN_SAMPLES] taps were made.
 */
class AcceptLatencyMeter {
    private val ring = LongArray(CAPACITY)
    private var count = 0
    private var next = 0

    fun add(ms: Long) = app.sabbaq.core.Platform.locked(this) {
        if (ms < 0 || ms > 60_000) return@locked
        ring[next] = ms; next = (next + 1) % CAPACITY; if (count < CAPACITY) count++
    }

    fun medianMs(): Long? = app.sabbaq.core.Platform.locked(this) {
        if (count < MIN_SAMPLES) return@locked null
        val sorted = ring.copyOf(count).sorted()
        if (count % 2 == 1) sorted[count / 2] else (sorted[count / 2 - 1] + sorted[count / 2]) / 2
    }

    companion object {
        const val CAPACITY = 20
        const val MIN_SAMPLES = 3
    }
}

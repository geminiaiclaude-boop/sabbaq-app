package app.sabbaq.service.engine

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * The remote package's answers run in the order the package gave them (audit 10 UPG-07). A screen read goes to the
 * package from the reader thread and its answer comes back to the main thread later, while an answer the main thread
 * asked for meanwhile ran at once: the package's later commands ran before its earlier ones. The package numbers each
 * answer ("seq", AcceptHost.handle); one that comes before the answer due is held until that one comes, and answers
 * held longer than a read may take ([flush]) run as they are, the missing one lost (a call that timed out).
 * Main thread only.
 */
class HostOrder {
    private var applied = 0L
    private val held = java.util.TreeMap<Long, JsonObject>()

    /** The answers to run now, in order, once [answer] came. An answer with no number (an older package) runs at once. */
    fun offer(answer: JsonObject): List<JsonObject> {
        val seq = (answer["seq"] as? JsonPrimitive)?.longOrNull ?: return listOf(answer)
        // A new isolate numbers from one again: what the old one left held runs first.
        if (seq == 1L && applied > 0L) return flush() + listOf(answer).also { applied = 1L } + drain()
        if (seq <= applied) return listOf(answer)
        if (seq != applied + 1 && applied > 0L) { held[seq] = answer; return emptyList() }
        applied = seq
        return listOf(answer) + drain()
    }

    /** Whether answers wait for an earlier one. */
    val waiting: Boolean get() = held.isNotEmpty()

    /** Every held answer, in order: the one they waited for is not coming. */
    fun flush(): List<JsonObject> {
        if (held.isEmpty()) return emptyList()
        val out = held.values.toList()
        applied = maxOf(applied, held.lastKey())
        held.clear()
        return out
    }

    fun clear() { applied = 0L; held.clear() }

    private fun drain(): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        while (true) {
            val next = held.remove(applied + 1) ?: break
            applied++
            out += next
        }
        return out
    }
}

/**
 * The inputs the package could not take yet (its isolate busy with a read, its settings being configured), sent again
 * in the order they came (audit 10 UPG-03): such an input fell to the phone's own cycle, so both cycles ran on the same
 * offer. Events that follow one another wait as the newest only, as the package reads the screen once for them; every
 * other input (a timer, a tap's answer, a read) waits as it is. Main thread only.
 */
class HostBacklog {
    private val queue = ArrayDeque<JsonObject>()

    val isEmpty: Boolean get() = queue.isEmpty()
    val size: Int get() = queue.size

    fun add(input: JsonObject) {
        if (input.kind() == "event" && queue.lastOrNull()?.kind() == "event") queue.removeLast()
        queue.addLast(input)
    }

    fun first(): JsonObject? = queue.firstOrNull()
    fun removeFirst() { queue.removeFirstOrNull() }
    fun clear() = queue.clear()

    private fun JsonObject.kind() = (this["e"] as? JsonPrimitive)?.content
}

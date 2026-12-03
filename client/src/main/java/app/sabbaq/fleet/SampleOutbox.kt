package app.sabbaq.fleet

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.UUID
import kotlinx.coroutines.sync.withLock

/**
 * Screen samples that could not be uploaded (no network, server busy, signed out for a moment), kept on disk so a
 * sample already counted against the day's budget is sent later instead of lost. Bounded to the daily cap (the oldest
 * goes first) and to [maxAgeMs]; [read] and [write] hold the whole box as one JSON text (a file on the phone).
 */
internal class SampleOutbox(
    private val read: () -> String?,
    private val write: (String) -> Unit,
    private val cap: Int = 20,
    private val maxAgeMs: Long = 3L * 24 * 60 * 60_000L,
) {
    enum class Sent {
        /** Stored by the server, or refused for good (retrying unchanged cannot help): leaves the box. */
        DONE,
        /** Network, server or session trouble: stays, and the drain stops until the next try. */
        KEEP,
    }

    private class Entry(val id: String, val at: Long, val body: JsonObject, val tries: Int = 0)

    private val lock = Any()
    private var entries: MutableList<Entry>? = null

    private fun loaded(): MutableList<Entry> = entries ?: run {
        val parsed = runCatching { Json.parseToJsonElement(read().orEmpty()) as JsonArray }.getOrNull().orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = (o["id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            val at = (o["at"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val body = o["body"] as? JsonObject ?: return@mapNotNull null
            Entry(id, at, body, (o["tries"] as? JsonPrimitive)?.longOrNull?.toInt() ?: 0)
        }.toMutableList()
        entries = parsed
        parsed
    }

    private fun persist(list: List<Entry>) {
        runCatching {
            write(JsonArray(list.map { buildJsonObject { put("id", it.id); put("at", it.at); put("body", it.body); put("tries", it.tries) } }).toString())
        }
    }

    fun add(body: JsonObject, nowMs: Long) = synchronized(lock) {
        val list = loaded()
        list.removeAll { nowMs - it.at > maxAgeMs || it.at - nowMs > maxAgeMs }
        list.add(Entry(UUID.randomUUID().toString(), nowMs, body))
        while (list.size > cap) list.removeAt(0)
        persist(list)
    }

    fun size(): Int = synchronized(lock) { loaded().size }

    /** One drain at a time (Gemini 279 #135): two together sent the same sample twice. */
    private val draining = kotlinx.coroutines.sync.Mutex()

    /**
     * Sends what waits: a missed offer's sample first (what the learning and the self-repair need most), then oldest
     * first; true when the box is empty afterwards. A sample kept [MAX_TRIES] times is given up, so one the server
     * cannot take never holds the others back for days.
     */
    suspend fun drain(nowMs: Long, send: suspend (JsonObject) -> Sent): Boolean = draining.withLock {
        val pending = synchronized(lock) {
            val list = loaded()
            if (list.removeAll { nowMs - it.at > maxAgeMs || it.at - nowMs > maxAgeMs || it.tries >= MAX_TRIES }) persist(list)
            list.sortedWith(compareBy<Entry> { if (urgent(it.body)) 0 else 1 }.thenBy { it.at })
        }
        for (entry in pending) {
            if (send(entry.body) == Sent.KEEP) {
                synchronized(lock) {
                    val list = loaded()
                    val i = list.indexOfFirst { it.id == entry.id }
                    if (i >= 0) list[i] = Entry(entry.id, entry.at, entry.body, entry.tries + 1)
                    persist(list)
                }
                return@withLock false
            }
            synchronized(lock) {
                val list = loaded()
                list.removeAll { it.id == entry.id }
                persist(list)
            }
        }
        synchronized(lock) { loaded().isEmpty() }
    }

    private fun urgent(body: JsonObject): Boolean =
        (body["reason"] as? JsonPrimitive)?.content?.let { it.startsWith("manual_") || it == "confirm_timeout" } == true

    companion object {
        const val MAX_TRIES = 5
    }
}

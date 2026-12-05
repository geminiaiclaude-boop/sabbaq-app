package app.sabbaq.core.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** One fare or pickup-time range the driver turned away from (audit 32-06); [untilMs] 0 = until removed. */
@Serializable
data class AvoidBand(val kind: String, val from: Double, val to: Double, val untilMs: Long = 0L, val addedMs: Long = 0L)

/**
 * «تجنّب رحلات مشابهة» (audit 32-06): from an offer in the decision log, a fare range (±10%) or a pickup range (±1
 * minute) the engine turns down from then on, alone and whatever «و» or «أو» says. At most [MAX]; overlapping ranges of
 * one kind and one end merge; a range ends at its [AvoidBand.untilMs] (the default is tonight's midnight, so a band
 * added in a hurry is not forgotten for days); an offer whose fare or time was not read is never turned down by it
 * (rule 1.5). Each band is listed and removable one by one or all at once on the conditions page.
 */
object AvoidanceBands {
    const val MAX = 16
    const val PRICE = "price"
    const val TIME = "time"
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(AvoidBand.serializer())

    fun parse(stored: String): List<AvoidBand> =
        if (stored.isBlank()) emptyList() else runCatching { json.decodeFromString(serializer, stored) }.getOrDefault(emptyList()).filter(::valid)

    fun encode(bands: List<AvoidBand>): String = if (bands.isEmpty()) "" else json.encodeToString(serializer, bands)

    private fun valid(b: AvoidBand): Boolean =
        (b.kind == PRICE || b.kind == TIME) && b.from.isFinite() && b.to.isFinite() && b.from >= 0.0 && b.to >= b.from

    fun active(bands: List<AvoidBand>, nowMs: Long): List<AvoidBand> = bands.filter { it.untilMs == 0L || it.untilMs > nowMs }

    /** The range an offer of [price] (or, with none read, [minutes]) stands for; null when neither was read. */
    fun similar(price: Double?, minutes: Int?, untilMs: Long, nowMs: Long): AvoidBand? = when {
        price != null && price > 0.0 -> AvoidBand(PRICE, kotlin.math.floor(price * 9.0) / 10.0, kotlin.math.ceil(price * 11.0) / 10.0, untilMs, nowMs)
        minutes != null && minutes >= 0 -> AvoidBand(TIME, (minutes - 1).coerceAtLeast(0).toDouble(), (minutes + 1).toDouble(), untilMs, nowMs)
        else -> null
    }

    /** [band] added: expired ones dropped, overlaps of the same kind and end merged, the oldest dropped past [MAX]. */
    fun add(bands: List<AvoidBand>, band: AvoidBand, nowMs: Long): List<AvoidBand> {
        var merged = band
        val kept = mutableListOf<AvoidBand>()
        for (b in active(bands, nowMs)) {
            if (b.kind == merged.kind && b.untilMs == merged.untilMs && b.from <= merged.to && merged.from <= b.to) {
                merged = merged.copy(from = minOf(b.from, merged.from), to = maxOf(b.to, merged.to))
            } else kept += b
        }
        return (kept + merged).sortedBy { it.addedMs }.takeLast(MAX)
    }

    /** The band that turns this offer down, or null. */
    fun rejecting(bands: List<AvoidBand>, price: Double?, minutes: Int?, nowMs: Long): AvoidBand? =
        active(bands, nowMs).firstOrNull { b ->
            when (b.kind) {
                PRICE -> price != null && price >= b.from && price <= b.to
                else -> minutes != null && minutes >= b.from && minutes <= b.to
            }
        }
}

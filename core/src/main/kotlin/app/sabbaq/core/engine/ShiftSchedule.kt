package app.sabbaq.core.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * One shift of the driver's week (audit 33-10): [days] 1 = Monday … 7 = Sunday, [start] and [end] minutes of the day
 * (an [end] before the [start] runs past midnight), and the fare, pickup time and hourly-return limits that hold in it.
 * A limit left null keeps the driver's own; nothing else (zones, turbo, tap points, the ride app) can be set by a shift.
 */
@Serializable
data class Shift(
    val name: String,
    val days: List<Int>,
    val start: Int,
    val end: Int,
    val minPrice: Double? = null,
    val maxTime: Int? = null,
    val minHourlyRate: Double? = null,
    val active: Boolean = true,
)

object ShiftSchedule {
    const val MAX = 12
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Shift.serializer())

    fun parse(stored: String): List<Shift> =
        if (stored.isBlank()) emptyList() else runCatching { json.decodeFromString(serializer, stored) }.getOrDefault(emptyList()).filter(::valid).take(MAX)

    fun encode(shifts: List<Shift>): String = if (shifts.isEmpty()) "" else json.encodeToString(serializer, shifts.take(MAX))

    fun valid(s: Shift): Boolean = s.name.isNotBlank() && s.name.length <= 30 && s.days.isNotEmpty() && s.days.all { it in 1..7 } &&
        s.start in 0 until 1440 && s.end in 0 until 1440 && s.start != s.end &&
        (s.minPrice == null || s.minPrice in 0.0..100_000.0) && (s.maxTime == null || s.maxTime in 0..240) &&
        (s.minHourlyRate == null || s.minHourlyRate in 0.0..100_000.0)

    /** The shift on at [day] (1–7) and [minute] (0–1439): the first in the list wins; a night shift counts from its start day. */
    fun active(shifts: List<Shift>, day: Int, minute: Int): Shift? = shifts.firstOrNull { s ->
        s.active && if (s.start < s.end) day in s.days && minute >= s.start && minute < s.end
        else (day in s.days && minute >= s.start) || ((if (day == 1) 7 else day - 1) in s.days && minute < s.end)
    }

    /** [c] with the shift's limits in place of the driver's own, each turning its condition on. */
    fun apply(c: EngineConfig, s: Shift?): EngineConfig {
        if (s == null) return c
        var r = c
        s.minPrice?.let { r = r.copy(priceEnabled = true, minPrice = it) }
        s.maxTime?.let { r = r.copy(timeEnabled = true, maxTime = it) }
        s.minHourlyRate?.let { r = r.copy(profitOn = true, minHourlyRate = it) }
        return r
    }
}

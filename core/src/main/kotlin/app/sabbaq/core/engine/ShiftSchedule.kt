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

    /**
     * The run of [s] holding at ([epochDay], [day] 1–7, [minute]): its name and the day it started, a night shift past
     * midnight having started the day before (Gemini 279 #270). Two runs of one shift never share it, so a driver's own
     * edit during one run steps that run aside and not the next.
     */
    fun runKey(s: Shift, epochDay: Long, day: Int, minute: Int): String {
        val startedYesterday = s.start >= s.end && minute < s.end && !(day in s.days && minute >= s.start)
        return s.name + "@" + (if (startedYesterday) epochDay - 1 else epochDay)
    }

    /** How long a shift's change waits for a tap's answer (Gemini 279 #270). */
    const val HOLD_MS = 1_500L

    /**
     * The shift to apply: [applied] kept while a tap waits for its answer ([tapPending]) and the change [now] was first
     * seen less than [HOLD_MS] ago, so a sent tap is never judged by limits that changed under it; else [now].
     */
    fun held(applied: Shift?, now: Shift?, changeSeenAtMs: Long, nowMs: Long, tapPending: Boolean): Shift? =
        if (now != applied && tapPending && nowMs - changeSeenAtMs in 0 until HOLD_MS) applied else now

    /** True when [after] changes a limit a shift sets (fare, pickup time, hourly return) against [before]. */
    fun limitsChanged(before: EngineConfig, after: EngineConfig): Boolean =
        before.priceEnabled != after.priceEnabled || before.minPrice != after.minPrice ||
            before.timeEnabled != after.timeEnabled || before.maxTime != after.maxTime ||
            before.profitOn != after.profitOn || before.minHourlyRate != after.minHourlyRate

    /**
     * [c] with the shift's limits in place of the driver's own, each turning its condition on. A limit of the driver's
     * that the shift's contradicts steps aside for the shift (the driver's ceiling 20 under a shift's floor 25 refused
     * every offer of the shift, silently); only the applied settings change, the saved ones stay.
     */
    fun apply(c: EngineConfig, s: Shift?): EngineConfig {
        if (s == null) return c
        var r = c
        s.minPrice?.let { r = r.copy(priceEnabled = true, minPrice = it, maxPrice = if (r.maxPrice > 0.0 && r.maxPrice < it) 0.0 else r.maxPrice) }
        s.maxTime?.let { r = r.copy(timeEnabled = true, maxTime = it, minTime = if (it > 0 && r.minTime > it) 0 else r.minTime) }
        s.minHourlyRate?.let { r = r.copy(profitOn = true, minHourlyRate = it) }
        return r
    }
}

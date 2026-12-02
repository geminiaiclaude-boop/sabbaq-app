package app.sabbaq.core

/** The day's earnings toward the goal: what is said at which share, and the pace (audit 33-11, Gemini 279 #271). */
object DailyEarnings {
    /** The shares of the goal said once a work day. */
    val MILESTONES = listOf(50, 80, 100)
    /** The pace is said only after this long since the day's first win: one ride says nothing of an hour. */
    const val PACE_AFTER_MS = 10 * 60 * 1000L

    /** The milestones a win from [before] to [after] reaches that were not said today ([said]). */
    fun crossed(before: Double, after: Double, goal: Double, said: Set<Int>): List<Int> {
        if (goal <= 0.0) return emptyList()
        return MILESTONES.filter { m -> m !in said && after * 100.0 >= goal * m && before * 100.0 < goal * m }
    }

    /** What the day earns an hour, and the minutes left to the goal at that pace (null without a goal or once reached). */
    data class Pace(val perHour: Double, val minutesToGoal: Int?)

    fun pace(earned: Double, firstAtMs: Long, nowMs: Long, goal: Double): Pace? {
        val elapsed = nowMs - firstAtMs
        if (firstAtMs <= 0L || elapsed < PACE_AFTER_MS || earned <= 0.0) return null
        val perHour = earned / (elapsed / 3_600_000.0)
        val left = goal - earned
        val minutes = if (goal > 0.0 && left > 0.0 && perHour > 0.0) kotlin.math.ceil(left / perHour * 60.0).toInt() else null
        return Pace(perHour, minutes)
    }
}

package app.sabbaq.core

/**
 * The driver's daily earnings goal (audit 33-11). A work day starts at [RESET_HOUR] in the morning, not at midnight,
 * so a night shift is not cut in two; its fares are the confirmed accepts' fares as the ride app showed them.
 */
object ShiftGoal {
    const val RESET_HOUR = 4

    /** The work day a local date and hour belong to: before [RESET_HOUR] it is the day before. */
    fun workDate(date: java.time.LocalDate, hour: Int): java.time.LocalDate = if (hour < RESET_HOUR) date.minusDays(1) else date

    /** The share reached, 0–1; null without a goal. */
    fun progress(earned: Double, goal: Double): Float? = if (goal <= 0.0) null else (earned / goal).coerceIn(0.0, 1.0).toFloat()
}

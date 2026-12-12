package app.chompass.ui.progress

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One calendar day on the calorie axis: a logged value, an untracked dash,
 *  or nothing — the day keeps its place instead of collapsing the bar row.
 */
data class CalorieSlot(
    val day: LocalDate,
    val kcal: Int?,
    val untracked: Boolean,
)

/** One [CalorieSlot] per calendar day in [start, end]; untracked days always
 *  carry `kcal = null` even if somehow logged, logged-at-zero stays 0. */
fun buildCalorieSlots(
    start: LocalDate,
    end: LocalDate,
    logged: Map<LocalDate, Int>,
    untracked: Set<String>,
): List<CalorieSlot> {
    if (start.isAfter(end)) return emptyList()
    val totalDays = ChronoUnit.DAYS.between(start, end).toInt() + 1
    return (0 until totalDays).map { i ->
        val day = start.plusDays(i.toLong())
        val untrackedDay = day.toString() in untracked
        CalorieSlot(
            day = day,
            kcal = if (untrackedDay) null else logged[day],
            untracked = untrackedDay,
        )
    }
}

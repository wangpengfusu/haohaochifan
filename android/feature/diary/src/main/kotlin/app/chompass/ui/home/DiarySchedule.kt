package app.chompass.ui.home

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Codeberg #77 part 3: stamp new food logs with a chosen clock time on the
 * selected Home day.
 *
 * [timeOverride] null keeps today's `now` (seconds included) and past/future
 * days at wall-clock time-of-day. When set, every day uses that clock time
 * (seconds stripped) so a 13:00 lunch session is one time, not per-row now.
 */
fun timestampForLogging(
    day: LocalDate,
    now: Instant,
    zone: ZoneId,
    timeOverride: LocalTime?,
): Instant {
    val nowZoned = now.atZone(zone)
    if (timeOverride == null && day == nowZoned.toLocalDate()) return now
    val clock = timeOverride?.withSecond(0)?.withNano(0) ?: nowZoned.toLocalTime()
    return day.atTime(clock).atZone(zone).toInstant()
}

/** Home / queue / week-strip forward window (Codeberg #96). Copy To wheels stay year-bounded only. */
const val DIARY_FUTURE_WEEKS = 8

fun maxDiaryNavDate(today: LocalDate): LocalDate =
    today.plusWeeks(DIARY_FUTURE_WEEKS.toLong())

fun canAdvanceDiaryDay(from: LocalDate, today: LocalDate): Boolean =
    !from.plusDays(1).isAfter(maxDiaryNavDate(today))

/** Paste destination mode: log at the current clock, or keep the source row's clock. */
enum class PasteTime { Logging, Original }

/**
 * Timestamp for a pasted row. Logging reuses the logging clock on [targetDate];
 * Original keeps the source row's wall-clock time on [targetDate].
 */
fun pasteTimestamp(
    pasteTime: PasteTime,
    targetDate: LocalDate,
    sourceTimestamp: Instant,
    now: Instant,
    zone: ZoneId,
    logTimeOverride: LocalTime?,
): Instant = when (pasteTime) {
    PasteTime.Logging -> timestampForLogging(targetDate, now, zone, logTimeOverride)
    PasteTime.Original -> timestampForLogging(targetDate, sourceTimestamp, zone, timeOverride = null)
}

/** Planned iff mode is on and this is a plan action or the target day is in the future. */
fun plannedFor(
    mode: Boolean,
    planAction: Boolean,
    targetDate: LocalDate,
    today: LocalDate,
): Boolean = mode && (planAction || targetDate.isAfter(today))

fun reviewLogTimeAfterOverride(
    current: LocalTime,
    override: LocalTime?,
    touched: Boolean,
): LocalTime = if (!touched && override != null) override.withSecond(0).withNano(0) else current

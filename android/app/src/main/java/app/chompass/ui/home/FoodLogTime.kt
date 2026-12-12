package app.chompass.ui.home

import app.chompass.models.FoodEntry
import app.chompass.models.MealCatalog
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Meal slot for new logs: shared daily windows at the stamped local clock, else [nowTime]. */
internal fun mealIdForLogging(
    catalog: MealCatalog,
    timeOverride: LocalTime?,
    nowTime: LocalTime,
): String = app.chompass.models.DiaryMealTiming.forStorage(timeOverride ?: nowTime)

/** Relog/copy always follow the new logging clock; legacy suggestion settings do not disable classification. */
internal fun loggingSlotFor(
    templateMealType: String,
    timesEnabled: Boolean,
    catalog: MealCatalog,
    timeOverride: LocalTime?,
    nowTime: LocalTime,
): String =
    mealIdForLogging(catalog, timeOverride, nowTime)

/**
 * Meal slot for a pasted row. Logging re-slots to the logging clock (via
 * [loggingSlotFor]); Original keeps the source row's slot.
 */
internal fun pasteMealType(
    pasteTime: PasteTime,
    sourceMealType: String,
    timesEnabled: Boolean,
    catalog: MealCatalog,
    logTimeOverride: LocalTime?,
    nowTime: LocalTime,
): String = when (pasteTime) {
    PasteTime.Logging -> loggingSlotFor(sourceMealType, timesEnabled, catalog, logTimeOverride, nowTime)
    PasteTime.Original -> sourceMealType
}

/**
 * Log now: future plans move to now (slot per the #102 rule); today/past
 * plans just clear the flag.
 */
internal fun confirmPlannedEntry(
    entry: FoodEntry,
    today: LocalDate,
    now: Instant,
    zone: ZoneId,
    timesEnabled: Boolean,
    catalog: MealCatalog,
): FoodEntry {
    // Log-now is only wired for planned rows; anything else passes through.
    if (!entry.planned) return entry
    val entryDay = entry.timestamp.atZone(zone).toLocalDate()
    if (!entryDay.isAfter(today)) return entry.copy(planned = false)
    val nowTime = now.atZone(zone).toLocalTime().withSecond(0).withNano(0)
    return entry.copy(
        timestamp = today.atTime(nowTime).atZone(zone).toInstant(),
        mealType = loggingSlotFor(entry.mealType, timesEnabled, catalog, null, nowTime),
        planned = false,
    )
}

/** UI prefill: classify by the actual chosen clock. */
internal fun suggestedSlotFor(
    timesEnabled: Boolean,
    catalog: MealCatalog,
    time: LocalTime,
): String =
    app.chompass.models.DiaryMealTiming.forStorage(time)

/**
 * Review-sheet default (Codeberg #102). Saved-meal templates follow
 * [loggingSlotFor]: clock slot when suggestions are on, stored slot when
 * off. Fresh analyses use [suggestedSlotFor].
 */
internal fun reviewSlotFor(
    templateMealType: String?,
    timesEnabled: Boolean,
    catalog: MealCatalog,
    timeOverride: LocalTime?,
    nowTime: LocalTime,
): String =
    if (templateMealType != null) {
        loggingSlotFor(templateMealType, timesEnabled, catalog, timeOverride, nowTime)
    } else {
        suggestedSlotFor(timesEnabled, catalog, timeOverride ?: nowTime)
    }

/**
 * Other rows in the same meal slot on [original]'s calendar day. Used by
 * Edit Food "apply this date and time to other items".
 */
internal fun siblingEntriesForTimeApply(
    dayEntries: List<FoodEntry>,
    original: FoodEntry,
    zone: ZoneId,
): List<FoodEntry> {
    val originalDay = original.timestamp.atZone(zone).toLocalDate()
    return dayEntries.filter { sibling ->
        sibling.id != original.id &&
            sibling.mealType == original.mealType &&
            sibling.timestamp.atZone(zone).toLocalDate() == originalDay
    }
}

package app.chompass.models

/** Plain per-day target numbers, no provenance. */
data class DayTargets(
    val calories: Int,
    val proteinG: Int,
    val carbsG: Int,
    val fatG: Int,
)

/** One day's resolved targets plus which day-type profile produced them. */
data class ResolvedDayTargets(
    val targets: DayTargets,
    /** Day-type profile in effect; null = base targets (plan off, empty, or fallback). */
    val profileId: String?,
    val profileName: String?,
)

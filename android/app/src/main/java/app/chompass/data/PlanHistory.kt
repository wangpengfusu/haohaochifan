package app.chompass.data

import app.chompass.models.FitnessPlan
import java.time.LocalDate

internal data class DatedPlan(val version: PlanVersion, val plan: FitnessPlan?)

/** The newest temporary interval supersedes earlier temporary edits, even after it expires. */
internal data class PlanHistory(
    val versions: List<DatedPlan> = emptyList(),
    val completed: Map<String, Long?> = emptyMap(),
    val token: String = "",
) {
    fun temporaryOn(date: LocalDate): DatedPlan? {
        val day = date.toString()
        val last = versions.lastOrNull { it.version.validTo != null && it.version.validFrom <= day }
        return last?.takeIf { day < checkNotNull(it.version.validTo) }
    }

    fun on(date: LocalDate, preserveCompletion: Boolean = false): FitnessPlan? {
        val day = date.toString()
        if (preserveCompletion && day in completed) {
            val revision = completed[day] ?: return null
            return versions.firstOrNull { it.version.revision == revision }?.plan
        }
        val base = versions.lastOrNull { it.version.validTo == null && it.version.validFrom <= day }?.plan
            ?: return null
        val temporary = temporaryOn(date)?.plan ?: return base
        return temporary.copy(nutrition = base.nutrition, paused = base.paused)
    }
}

internal val PreferencesStore.planHistory get() = plans.history

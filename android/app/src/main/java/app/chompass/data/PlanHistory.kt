package app.chompass.data

import app.chompass.models.FitnessPlan
import java.time.LocalDate

internal data class DatedPlan(val version: PlanVersion, val plan: FitnessPlan?)

/** The newest temporary interval supersedes earlier temporary edits, even after it expires. */
internal data class PlanHistory(
    val versions: List<DatedPlan> = emptyList(),
    val completed: Map<String, PlanCompletion> = emptyMap(),
    val token: String = "",
) {
    fun training(date: LocalDate) = trainingDay(versions, date, completed[date.toString()])

    fun temporaryOn(date: LocalDate, nutrition: Boolean = false): DatedPlan? {
        val day = date.toString()
        val last = versions.lastOrNull {
            it.version.validTo != null && it.version.validFrom <= day && (it.version.source == "nutrition") == nutrition
        }
        return last?.takeIf { day < checkNotNull(it.version.validTo) }
    }

    fun on(date: LocalDate, preserveCompletion: Boolean = false): FitnessPlan? {
        val day = date.toString()
        if (preserveCompletion && day in completed) {
            return training(date).prescription?.plan
        }
        val base = versions.lastOrNull { it.version.validTo == null && it.version.validFrom <= day }?.plan
            ?: return null
        val training = temporaryOn(date)?.plan ?: base
        val nutrition = temporaryOn(date, nutrition = true)?.plan?.nutrition ?: base.nutrition
        return training.copy(nutrition = nutrition, paused = base.paused)
    }
}

internal val PreferencesStore.planHistory get() = plans.history

package app.chompass.data

import app.chompass.models.FitnessPlan
import app.chompass.models.GoalJournalEntry
import app.chompass.models.MacroPlanResolver
import app.chompass.models.UserProfile
import java.time.LocalDate

/** The newest temporary interval supersedes earlier temporary edits, even after it expires. */
internal data class PlanHistory(
    val versions: List<DatedPlan> = emptyList(),
    val completed: Map<String, PlanCompletion> = emptyMap(),
    val token: String = "",
    val feedback: Map<String, TrainingFeedback> = emptyMap(),
) {
    fun training(date: LocalDate) = trainingDay(versions, date, completed[date.toString()]
        ?: feedback[date.toString()]?.takeIf { it.outcome.isNotEmpty() })

    fun temporaryOn(date: LocalDate, nutrition: Boolean = false): DatedPlan? {
        val day = date.toString()
        val last = versions.lastOrNull {
            it.version.validTo != null && it.version.validFrom <= day &&
                (it.version.source != "single" || day < checkNotNull(it.version.validTo)) && (it.version.source == "nutrition") == nutrition
        }
        return last?.takeIf { day < checkNotNull(it.version.validTo) }
    }

    fun targetsOn(date: LocalDate, today: LocalDate, profile: UserProfile?, journal: List<GoalJournalEntry>) =
        MacroPlanResolver.diaryTargets(journal, profile, date, today, on(date)?.nutrition,
            temporaryOn(date, nutrition = true) != null)

    fun on(date: LocalDate, preserveCompletion: Boolean = false): FitnessPlan? {
        val day = date.toString()
        if (preserveCompletion && (day in completed || feedback[day]?.outcome?.isNotEmpty() == true)) {
            return training(date).prescription?.plan
        }
        val base = versions.lastOrNull { it.version.validTo == null && it.version.validFrom <= day }?.plan
            ?: return null
        val training = trainingDay(versions, date).prescription?.plan ?: base
        val nutrition = temporaryOn(date, nutrition = true)?.plan?.nutrition ?: base.nutrition
        return training.copy(nutrition = nutrition, paused = base.paused)
    }
}

internal val PreferencesStore.planHistory get() = plans.history

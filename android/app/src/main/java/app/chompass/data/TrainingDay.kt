package app.chompass.data

import app.chompass.models.FitnessPlan
import java.time.LocalDate

internal data class TrainingSession(
    val id: String,
    val planRevision: Long,
    val scheduledDate: String,
    val zone: String,
    val prescribedContent: FitnessPlan,
    val replacesSessionId: String?,
    val cancelledAt: Long? = null,
)

internal data class TrainingDay(val prescription: DatedPlan?, val sessions: List<TrainingSession>) {
    val current get() = sessions.lastOrNull()?.takeIf { it.cancelledAt == null }
    val scheduled get() = prescription?.plan?.let { current != null }
}

/**
 * Replay immutable revisions only for the requested calendar day. The revision that
 * activates a prescription gives a resumed session its own identity. A completion
 * freezes that day's replay until the check-in is revoked.
 */
internal fun trainingDay(versions: List<DatedPlan>, date: LocalDate, done: PlanCompletion? = null): TrainingDay {
    if (done != null && done.planRevision == null) return TrainingDay(null, emptyList())
    val key = date.toString()
    val sessions = mutableListOf<TrainingSession>()
    var baseline: DatedPlan? = null
    var override: DatedPlan? = null
    var prescription: DatedPlan? = null
    for (row in versions) {
        val version = row.version
        if (version.validFrom > key || version.source == "nutrition") continue
        if (version.validTo == null) baseline = row else override = row.takeIf { key < version.validTo }
        val base = baseline?.plan
        prescription = when {
            base == null || base.paused -> baseline
            override?.plan?.paused == true -> override.copy(plan = override.plan.copy(paused = false))
            else -> override ?: baseline
        }
        val plan = prescription?.plan
        val next = prescription?.version?.takeIf {
            plan != null && !plan.paused && date.dayOfWeek.value in plan.trainingDays
        }
        val last = sessions.lastOrNull()
        val active = last?.takeIf { it.cancelledAt == null }
        if (active?.planRevision != next?.revision) {
            if (active != null) sessions[sessions.lastIndex] = active.copy(cancelledAt = version.recordedAt)
            if (next != null) sessions.add(TrainingSession(
                "$key:${version.revision}", next.revision, key, next.zone, checkNotNull(plan), last?.id,
            ))
        }
        if (done != null) {
            if (done.sessionId != null && sessions.lastOrNull()?.id == done.sessionId) break
            if (done.sessionId == null && version.revision == done.planRevision) break
        }
    }
    return TrainingDay(prescription, sessions)
}

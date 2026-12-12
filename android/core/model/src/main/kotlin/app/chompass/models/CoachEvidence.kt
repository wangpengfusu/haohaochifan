package app.chompass.models

import kotlinx.serialization.Serializable

@Serializable
data class EvidenceWindow(val taskType: String, val fromDate: String, val toDateExclusive: String)

@Serializable
data class DailyEvidence(
    val date: String,
    val loggedKcal: Int?,
    val coverage: String,
    val scheduled: Boolean?,
    val completed: Boolean,
    val legacyCheckin: Boolean,
    val sessionId: String? = null,
    val pendingNutrition: Boolean = false,
    val outcome: String? = null,
)

@Serializable
data class CoachEvidence(
    val query: EvidenceWindow,
    val days: List<DailyEvidence>,
    val loggedDays: Int,
    val loggedKcal: Long?,
    val completeDays: Int,
    val completeKcal: Long?,
    val scheduledSessions: Int,
    val completedSessions: Int,
    val unknownScheduleDays: Int,
    val calculationVersion: Int = 1,
)

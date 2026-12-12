package app.chompass.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first

internal fun TrainingFeedback.validate() {
    require(outcome in listOf("", "部分完成", "主动休息", "未练"))
    require(fit in listOf("", "合适", "太累", "太轻松"))
    require(minutes == null || minutes in 1..1440)
    require(reason.length <= 140)
}

internal suspend fun PreferencesStore.recordFeedback(
    history: PlanHistory, day: LocalDate, outcome: String, reason: String, fit: String, minutes: Int?,
) = plans.write("feedback") { state ->
    if (state.token != history.token) throw PlanConflict()
    val session = history.training(day).current ?: throw PlanConflict()
    require(day <= LocalDate.now(ZoneId.of(session.zone)))
    require(outcome.isEmpty() || day.toString() !in history.completed)
    val row = TrainingFeedback(session.id, day.toString(), session.planRevision, outcome,
        reason.trim(), fit, minutes, System.currentTimeMillis())
    row.validate()
    plans.dao.putFeedback(listOf(row))
    state.copy(token = UUID.randomUUID().toString())
}

internal data class WeeklyReview(
    val recorded: Int, val complete: Int, val partial: Int, val unknown: Int, val fasted: Int,
    val average: Int?, val finished: Int, val due: Int, val outcomes: Map<String, Int>,
    val missingPlan: Int, val recommendations: Int, val executed: Int, val pendingNutrition: Int,
    val feedback: Int,
)

internal suspend fun PreferencesStore.weeklyReview(history: PlanHistory, monday: LocalDate, today: LocalDate) = withFoodRead {
    val zone = ZoneId.systemDefault()
    val end = minOf(monday.plusDays(6), today)
    val days = (0L..6L).map { monday.plusDays(it) }.filter { it <= end }
    val rows = diary.range(monday, end).filterNot { it.planned }
    val logs = rows.groupBy { it.timestamp.atZone(zone).toLocalDate() }
    val marks = chatStore.database.evidence().coverageBetween(monday.toString(), end.plusDays(1).toString())
        .associate { it.date to it.status }
    val tasks = chatStore.database.meals().all().map { it.task() }
    val notes = tasks.filter { it.stage == MealStage.NOTE }.map { it.day }.toSet()
    val untracked = untrackedDays.first()
    val recorded = days.filter { it in logs || it.toString() in notes }
    val totals = recorded.filter { marks[it.toString()] == "complete" && it.toString() !in notes && it.toString() !in untracked }
        .map { logs.getValue(it).sumOf { food -> food.calories } }
    val fasted = days.count { it !in recorded && it.toString() !in untracked && marks[it.toString()] == "fasted" }
    val partial = days.count { (it in recorded || it.toString() in untracked || marks[it.toString()] == "partial") } - totals.size
    var missing = 0
    var feedback = 0
    val results = days.mapNotNull { day ->
        val schedule = history.training(day)
        if (schedule.prescription?.plan == null) missing++
        val session = schedule.current ?: return@mapNotNull null
        if (schedule.prescription?.version?.source == "welcome") return@mapNotNull null
        val report = history.feedback[day.toString()]?.takeIf { it.id == session.id }
        if (report != null && (report.fit.isNotEmpty() || report.reason.isNotEmpty())) feedback++
        when {
            history.completed[day.toString()]?.sessionId == session.id -> "完成"
            !report?.outcome.isNullOrEmpty() -> report.outcome
            day < today -> "未记录"
            else -> null
        }
    }.groupingBy { it }.eachCount()
    val shown = tasks.filter { task ->
        task.shownAt?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() in days } == true
    }
    val linked = shown.mapNotNull { it.entryId }.distinct().chunked(500)
        .flatMap { diary.dao.entries(it) }.associate { it.id to diary.decode(it) }
    val eaten = shown.filter { task ->
        val name = task.recommended ?: return@filter false
        when (task.stage) {
            MealStage.EATEN -> linked[task.entryId]?.let { !it.planned && it.name == name } == true
            MealStage.NOTE -> (task.note ?: task.draft).name == name
            else -> false
        }
    }
    WeeklyReview(recorded.size, totals.size, partial, days.size - totals.size - partial - fasted, fasted,
        totals.takeIf { it.isNotEmpty() }?.average()?.roundToInt(), results["完成"] ?: 0, results.values.sum(),
        results, missing, shown.size, eaten.size, eaten.count { it.stage == MealStage.NOTE }, feedback)
}

internal suspend fun PreferencesStore.adoptWelcome(history: PlanHistory) = plans.write("adopt") { state ->
    if (history.token != state.token || state.plan == null ||
        plans.dao.versions().lastOrNull { it.validTo == null }?.source != "welcome") throw PlanConflict()
    val next = state.copy(planRevision = state.planRevision + 1)
    plans.dao.insertVersions(listOf(PlanVersion.current(next, "adopt")))
    next
}

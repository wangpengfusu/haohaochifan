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
    completed: Boolean = day.toString() in history.completed,
) = plans.write("feedback") { state ->
    if (state.token != history.token) throw PlanConflict()
    val schedule = history.training(day)
    val session = schedule.current ?: throw PlanConflict()
    require(day <= LocalDate.now(ZoneId.of(session.zone)))
    require(outcome.isEmpty() || !completed)
    val row = TrainingFeedback(session.id, day.toString(), session.planRevision, outcome,
        reason.trim(), fit, minutes, System.currentTimeMillis())
    row.validate()
    if (completed != (day.toString() in history.completed)) {
        if (completed) plans.addCheckIn(day.toString(), schedule)
        else plans.dao.revoke(day.toString(), row.updatedAt)
    }
    plans.dao.putFeedback(listOf(row))
    state.copy(token = UUID.randomUUID().toString())
}

internal data class WeeklyReview(
    val recorded: Int, val complete: Int, val partial: Int, val unknown: Int, val fasted: Int,
    val average: Int?, val finished: Int, val due: Int, val outcomes: Map<String, Int>,
    val missingPlan: Int, val recommendations: Int, val executed: Int, val pendingNutrition: Int,
    val feedback: Int, val comparison: MealComparison? = null, val legacy: Int = 0,
    val orderSummary: OrderSummary? = null,
    val foodDays: List<String> = emptyList(),
)

internal fun MealTask.shownInWeek(days: List<LocalDate>, zone: ZoneId, learning: String?): Boolean {
    fun inWeek(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDate() in days
    if (shownAt?.let(::inWeek) == true) return true
    val selected = offer() ?: return false
    return learning != null && selected.learning == learning && inWeek(selected.shownAt)
}

internal data class OrderSummary(
    val selected: Int, val shown: Int, val changed: Int,
    val notes: String, val followed: String, val unknown: Int,
)

internal fun orderSummary(
    tasks: List<MealTask>, linked: Map<String, app.chompass.models.FoodEntry>, learning: String,
    days: List<LocalDate>, zone: ZoneId,
): OrderSummary? {
    val shown = tasks.flatMap { task -> task.offers.filter {
        it.learning == learning && Instant.ofEpochMilli(it.shownAt).atZone(zone).toLocalDate() in days
    } }.distinctBy { it.id }
    if (shown.isEmpty()) return null
    val selectedIds = shown.mapTo(mutableSetOf()) { it.id }
    val selected = tasks.filter { it.selectedOffer in selectedIds && it.stage != MealStage.CLOSED }
        .distinctBy { it.selectedOffer }
    val responses = selected.filter { it.offer()?.remove == true && it.ateRecommendation(linked[it.entryId]) }
        .map { (it.note ?: it.draft).response }
    val done = responses.count { it == "ok" }
    val noted = done + responses.count { it == "kitchen" }
    val known = noted + responses.count { it == "forgot" }
    val changed = selected.count { (it.note ?: it.draft).identity == "changed" }
    fun ratio(n: Int, d: Int) = if (d == 0) "—" else "$n/$d"
    return OrderSummary(selected.size, shown.size, changed, ratio(noted, known), ratio(done, noted), responses.size - known)
}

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
    val foodDays = days.map { day ->
        val key = day.toString()
        when {
            key in untracked || key in notes -> "部分记录"
            day in logs && marks[key] == "complete" -> "完整记录"
            day in logs || marks[key] == "partial" -> "部分记录"
            marks[key] == "fasted" -> "禁食"
            else -> "未知"
        }
    }
    val totals = days.filterIndexed { index, _ -> foodDays[index] == "完整记录" }
        .map { logs.getValue(it).sumOf { food -> food.calories } }
    val fasted = foodDays.count { it == "禁食" }
    val partial = foodDays.count { it == "部分记录" }
    val missing = days.count { history.training(it).prescription?.plan == null }
    val sessions = history.reviewSessions(monday, today).filter { it.day <= end }
    val feedback = sessions.count { it.feedback?.let { row -> row.fit.isNotEmpty() || row.reason.isNotEmpty() } == true }
    val results = sessions.filterNot { it.day == today && it.status == "未记录" }
        .groupingBy { it.status }.eachCount()
    val shown = tasks.filter { task ->
        task.shownAt?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() in days } == true
    }
    val state = CoachMemoryRepository(this).current()
    val compare = state.enabled && state.mealLearning != null && today in days
    val learning = state.mealLearning.takeIf { state.enabled }
    val linked = linkedMeals(if (compare) tasks else tasks.filter { it.shownInWeek(days, zone, learning) })
    val eaten = shown.filter { it.ateRecommendation(linked[it.entryId]) }
    val comparison = if (compare) mealComparison(tasks, linked, state, today) else null
    WeeklyReview(recorded.size, totals.size, partial, days.size - totals.size - partial - fasted, fasted,
        totals.takeIf { it.isNotEmpty() }?.average()?.roundToInt(), results["完成"] ?: 0, results.values.sum(),
        results, missing, shown.size, eaten.size, eaten.count { it.stage == MealStage.NOTE }, feedback, comparison,
        shown.count { it.offers.isEmpty() },
        learning?.let { orderSummary(tasks, linked, it, days, zone) }, foodDays)
}

internal suspend fun PreferencesStore.adoptWelcome(history: PlanHistory) = plans.write("adopt") { state ->
    if (history.token != state.token || state.plan == null ||
        plans.dao.versions().lastOrNull { it.validTo == null }?.source != "welcome") throw PlanConflict()
    val next = state.copy(planRevision = state.planRevision + 1)
    plans.dao.insertVersions(listOf(PlanVersion.current(next, "adopt")))
    next
}

package app.chompass.models

import java.time.LocalDate

fun evidenceWindow(query: String, today: LocalDate): EvidenceWindow {
    val lastWeek = Regex("上周|上星期|last week", RegexOption.IGNORE_CASE).containsMatchIn(query)
    val thisWeek = Regex("这周|本周|this week", RegexOption.IGNORE_CASE).containsMatchIn(query)
    val task = when {
        lastWeek || thisWeek || Regex("周报|周总结|周回顾|最近[七7]天|weekly|last 7 days", RegexOption.IGNORE_CASE).containsMatchIn(query) -> "weeklyReview"
        Regex("计划|调整|plan", RegexOption.IGNORE_CASE).containsMatchIn(query) -> "adjustPlan"
        Regex("记餐|记录|吃了|log |ate ", RegexOption.IGNORE_CASE).containsMatchIn(query) -> "logMeal"
        else -> "mealAdvice"
    }
    val monday = today.minusDays(today.dayOfWeek.value - 1L)
    val start = when {
        lastWeek -> monday.minusDays(7)
        thisWeek -> monday
        task == "weeklyReview" || task == "adjustPlan" -> today.minusDays(6)
        else -> today
    }
    return EvidenceWindow(task, start.toString(), (if (lastWeek) monday else today.plusDays(1)).toString())
}

fun summarizeEvidence(window: EvidenceWindow, days: List<DailyEvidence>): CoachEvidence {
    val logged = days.mapNotNull { it.loggedKcal }
    val complete = days.filter { it.coverage == "complete" }.mapNotNull { it.loggedKcal }
    val scheduled = days.filter { it.scheduled == true }
    return CoachEvidence(
        window, days, logged.size, logged.takeIf { it.isNotEmpty() }?.sumOf { it.toLong() },
        complete.size, complete.takeIf { it.isNotEmpty() }?.sumOf { it.toLong() },
        scheduled.size, scheduled.count { it.completed && !it.legacyCheckin }, days.count { it.scheduled == null },
    )
}

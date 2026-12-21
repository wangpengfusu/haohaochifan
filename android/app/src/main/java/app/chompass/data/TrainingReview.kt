package app.chompass.data

import android.content.res.Resources
import app.chompass.R
import java.time.LocalDate
import java.time.format.TextStyle

internal data class Workout(val title: String, val body: String, val sections: Map<String, String>)

internal fun String.workout(order: Int): Workout? {
    val headings = Regex("""(?m)^[ \t]*第[ \t]*(\d+)[ \t]*次[ \t]*[｜|][ \t]*(.+)$""").findAll(this).toList()
    val index = headings.indexOfFirst { it.groupValues[1].toIntOrNull() == order }
    if (index < 0) return null
    val heading = headings[index]
    val body = substring(heading.range.last + 1, headings.getOrNull(index + 1)?.range?.first ?: length).trim()
    val fields = Regex("""(?m)^[ \t]*(热身|力量|放松|提示)[：:][ \t]*""").findAll(body).toList()
    val values = fields.mapIndexed { i, field ->
        field.groupValues[1] to body.substring(field.range.last + 1, fields.getOrNull(i + 1)?.range?.first ?: body.length).trim()
    }.toMap()
    return Workout(heading.groupValues[2].trim(), body, values)
}

internal data class ReviewSession(
    val day: LocalDate,
    val session: TrainingSession,
    val status: String,
    val feedback: TrainingFeedback?,
) {
    fun weekday(resources: Resources) = day.dayOfWeek.getDisplayName(TextStyle.SHORT, resources.configuration.locales[0])

    fun title(resources: Resources): String {
        val plan = session.prescribedContent
        val order = plan.trainingDays.indexOf(day.dayOfWeek.value) + 1
        return plan.instructions.workout(order)?.title ?: plan.title.ifBlank { resources.getString(R.string.review_workout) }
    }
    val trained get() = status == "完成" || status == "部分完成"
}

internal fun PlanHistory.reviewSessions(monday: LocalDate, today: LocalDate): List<ReviewSession> =
    (0L..6L).mapNotNull { offset ->
        val day = monday.plusDays(offset)
        val scheduled = training(day)
        val session = scheduled.current ?: return@mapNotNull null
        if (scheduled.prescription?.version?.source == "welcome") return@mapNotNull null
        val row = feedback[day.toString()]?.takeIf { it.id == session.id && day <= today }
        val checkIn = completed[day.toString()]
        val done = checkIn?.sessionId?.let { it == session.id } ?: (checkIn?.planRevision == session.planRevision)
        val status = when {
            day > today -> "待训练"
            done -> "完成"
            !row?.outcome.isNullOrEmpty() -> row.outcome
            else -> "未记录"
        }
        ReviewSession(day, session, status, row)
    }

internal data class TrainingNote(val title: String, val message: String)

internal fun trainingNote(
    resources: Resources, sessions: List<ReviewSession>, currentWeek: Boolean, recoveryToday: Boolean,
): TrainingNote {
    fun text(id: Int, vararg args: Any) = resources.getString(id, *args)
    fun ReviewSession.description(): String {
        val label = title(resources).takeIf { it.length in 1..10 } ?: text(R.string.review_workout)
        return weekday(resources) + " · " + label
    }
    val week = text(if (currentWeek) R.string.review_this else R.string.review_past)
    val active = sessions.filter { it.trained }
    val rest = sessions.lastOrNull { it.status == "主动休息" }
    val skipped = sessions.lastOrNull { it.status == "未练" }
    if (sessions.isEmpty()) return TrainingNote(text(R.string.review_none, week), text(R.string.review_none_note))
    if (active.isEmpty()) {
        if (rest != null) return TrainingNote(text(R.string.review_rest, rest.weekday(resources)), text(R.string.review_rest_note))
        if (skipped != null) return TrainingNote(text(R.string.review_skip, skipped.weekday(resources)), text(R.string.review_skip_note))
        val message = when {
            sessions.all { it.status == "待训练" } -> text(R.string.review_first, sessions.first().weekday(resources))
            recoveryToday -> text(R.string.review_recovery)
            else -> text(R.string.review_later)
        }
        return TrainingNote(text(R.string.review_planned, week, sessions.size), message)
    }

    // A prescription is not evidence of time spent. Omit the total if any duration is missing.
    val minutes = active.mapNotNull { it.feedback?.minutes }
    val days = resources.getString(
        if (currentWeek) R.string.fitness_review_days_this_week else R.string.fitness_review_days_past_week,
        active.size,
    )
    val title = if (minutes.size == active.size) {
        resources.getString(R.string.fitness_review_total_minutes, days, minutes.sum())
    } else days
    val tired = active.lastOrNull { it.feedback?.fit == "太累" }
    val partial = active.lastOrNull { it.status == "部分完成" }
    val fit = active.lastOrNull { !it.feedback?.fit.isNullOrEmpty() }
    val message = when {
        tired != null -> {
            val time = tired.feedback?.minutes
            if (tired.status == "部分完成" && time != null) {
                text(R.string.review_tired_short, tired.weekday(resources), time)
            } else text(R.string.review_tired, tired.description())
        }
        rest != null -> {
            val later = active.firstOrNull { it.day > rest.day }
            if (later != null) text(R.string.review_again, rest.weekday(resources), later.weekday(resources))
            else text(R.string.review_rest_note)
        }
        partial != null -> partial.feedback?.minutes?.let {
            text(R.string.review_partial_time, partial.weekday(resources), it)
        } ?: text(R.string.review_partial_note, partial.weekday(resources))
        fit?.feedback?.fit == "太轻松" -> text(R.string.review_easy, fit.description())
        fit != null -> text(R.string.review_right, fit.description())
        skipped != null -> text(R.string.review_missed, skipped.weekday(resources))
        active.size == sessions.size -> text(R.string.review_all)
        else -> text(R.string.review_last, active.last().description())
    }
    return TrainingNote(title, message)
}

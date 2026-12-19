package app.chompass.data

import android.content.res.Resources
import app.chompass.R
import java.time.LocalDate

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
    val weekday get() = "周${"一二三四五六日"[day.dayOfWeek.value - 1]}"
    val title: String get() {
        val plan = session.prescribedContent
        val order = plan.trainingDays.indexOf(day.dayOfWeek.value) + 1
        return plan.instructions.workout(order)?.title ?: plan.title.ifBlank { "训练" }
    }
    val description get() = "${weekday}的" + (title.takeIf { it.length in 1..10 } ?: "训练")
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
    val week = if (currentWeek) "这周" else "那周"
    val active = sessions.filter { it.trained }
    val rest = sessions.lastOrNull { it.status == "主动休息" }
    val skipped = sessions.lastOrNull { it.status == "未练" }
    if (sessions.isEmpty()) return TrainingNote("${week}暂无可回顾的训练", "这几天过得怎么样？想动一动的时候，我陪你。")
    if (active.isEmpty()) {
        if (rest != null) return TrainingNote("${rest.weekday}，你选择了休息", "给自己留点喘口气的时间，真好。")
        if (skipped != null) return TrainingNote("${skipped.weekday}没有训练", "偶尔放一放也没关系。想再开始时，我陪你。")
        val message = when {
            sessions.all { it.status == "待训练" } -> "第一次训练在${sessions.first().weekday}，到时候我们一起开始。"
            recoveryToday -> "今天是恢复日，先好好歇一歇吧。想起哪天练过，我们再一起记。"
            else -> "想起哪天练过，就从那天记起吧。我陪你慢慢来。"
        }
        return TrainingNote("${week}安排了 ${sessions.size} 次训练", message)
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
            val encouragement = if (tired.status == "部分完成" && time != null) "那 $time 分钟也算数呀。" else ""
            if (encouragement.isNotEmpty()) "你说${tired.weekday}有点累。${encouragement}\n按自己的节奏来，我陪你。"
            else "${tired.description}让你觉得有点累。下次我们可以把节奏放慢一点。"
        }
        rest != null -> {
            val later = active.firstOrNull { it.day > rest.day }
            if (later != null) "${rest.weekday}你给自己放了个假，${later.weekday}又回来练了。你有自己的节奏，真好。"
            else "${rest.weekday}你给自己留了点休息时间。愿意照顾自己的感受，真好。"
        }
        partial != null -> {
            val effort = partial.feedback?.minutes?.let { "练了 $it 分钟" } ?: "做了部分动作"
            "${partial.weekday}你$effort。练到哪儿就记到哪儿，每一点努力都算数。"
        }
        fit?.feedback?.fit == "太轻松" -> "${fit.description}对你来说很轻松。下次想加点挑战的话，我们一起挑。"
        fit != null -> "${fit.description}，你说强度刚好。找到舒服的节奏，真替你开心。"
        skipped != null -> "${skipped.weekday}没练也没关系。你为自己腾出的时间，都值得记下来。"
        active.size == sessions.size -> {
            val details = active.joinToString("、") { it.description }
            val plan = if (details.length <= 26) details else "计划里的 ${sessions.size} 次训练"
            plan + (if (active.size == 1) "完成啦" else "都完成啦") + "，真替你开心！"
        }
        else -> "${active.last().description}完成啦。能给自己留出这段时间，真好。"
    }
    return TrainingNote(title, message)
}

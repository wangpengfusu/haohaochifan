package app.chompass.models

import kotlinx.serialization.Serializable

/** A user-owned weekly exercise rhythm, stored locally and optional by default. */
@Serializable
data class FitnessPlan(
    /** ISO weekday numbers, Monday = 1 through Sunday = 7. */
    val trainingDays: List<Int>,
    val sessionMinutes: Int,
    val paused: Boolean = false,
    val title: String = "",
    val instructions: String = "",
) {
    fun normalized(): FitnessPlan = copy(
        trainingDays = trainingDays.distinct().filter { it in 1..7 }.sorted(),
        sessionMinutes = sessionMinutes.coerceIn(10, 180),
    )
}

/** Both the draft and the approved plan use the same fields. Weekdays are ISO 1–7. */
fun FitnessPlan.validatedDraft(): FitnessPlan {
    require(trainingDays.isNotEmpty() && trainingDays.size <= 7 && trainingDays.all { it in 1..7 } &&
        trainingDays.distinct().size == trainingDays.size) { "请选择有效的训练日。" }
    require(sessionMinutes in 10..180) { "每次训练时长应为 10–180 分钟。" }
    require(title.trim().length in 1..100 && instructions.trim().length in 1..5000) { "请填写计划名称和训练内容。" }
    return copy(title = title.trim(), instructions = instructions.trim(), trainingDays = trainingDays.sorted())
}

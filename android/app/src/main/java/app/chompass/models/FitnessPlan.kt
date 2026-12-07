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
    val nutrition: PlanNutrition? = null,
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
    nutrition?.validated()
    return copy(title = title.trim(), instructions = instructions.trim(), trainingDays = trainingDays.sorted())
}

/** Explicit, approved daily targets; no invented age, sex or calculated profile is needed. */
@Serializable
data class PlanNutrition(
    val calories: Int,
    val proteinG: Int,
    val carbsG: Int,
    val fatG: Int,
    val guidance: String,
    val effectiveFrom: String? = null,
) {
    fun validated(): PlanNutrition {
        require(calories in 1..10000 && proteinG in 0..1000 && carbsG in 0..2000 && fatG in 0..1000) {
            "请检查饮食目标的数值。"
        }
        require(kotlin.math.abs(proteinG * 4 + carbsG * 4 + fatG * 9 - calories) <= maxOf(100, calories / 10)) {
            "热量与三大营养素不一致，请调整后确认。"
        }
        require(guidance.trim().length in 1..5000) { "请补充饮食安排。" }
        return copy(guidance = guidance.trim())
    }
    fun targets() = DayTargets(calories, proteinG, carbsG, fatG)
    fun summary() = "每天 $calories kcal · 蛋白质 $proteinG g · 碳水 $carbsG g · 脂肪 $fatG g"
    fun applyTo(profile: UserProfile) = profile.copy(
        customCalories = calories, customProtein = proteinG, customCarbs = carbsG, customFat = fatG,
        proteinTargetMode = ProteinTargetMode.GRAMS_PER_DAY, proteinGramsPerKg = null,
        autoBalanceMacro = null, goalSource = GoalSource.MANUAL,
        macroPlan = profile.macroPlan?.copy(enabled = false),
    )
}

fun isPlanConfirmation(text: String): Boolean =
    text.trim().trimEnd('。', '！', '!', '.', ' ').let {
        it in setOf("确认", "确认计划", "确认这个计划", "确认执行", "按这个计划执行", "就按这个计划", "就按这个来")
    }

fun planConfirmationReceipt(plan: FitnessPlan): String = if (plan.nutrition != null)
    "计划已确认。饮食目标已更新到今日摄入，训练安排已更新到我的健身计划。"
else "训练安排已更新到我的健身计划。今日摄入沿用原饮食目标，这次没有设置新的饮食目标。"

package app.chompass.models

import kotlinx.serialization.Serializable

/** Optional reference values. They do not imply an age, a goal, or a dated measurement. */
@Serializable
data class CoachGuide(
    val stage: Stage = Stage.PROFILE,
    val heightCm: Double? = null,
    val weightKg: Double? = null,
    val fatPercent: Double? = null,
) {
    enum class Stage { PROFILE, PLAN, DONE }

    fun facts(): String = listOfNotNull(
        heightCm?.let { "身高 ${it} cm" },
        weightKg?.let { "体重 ${it} kg" },
        fatPercent?.let { "体脂率 ${it}%" },
    ).joinToString(" · ")

    fun withDetails(height: String, weight: String, fat: String): CoachGuide {
        fun number(text: String, range: ClosedFloatingPointRange<Double>, label: String): Double? {
            if (text.isBlank()) return null
            return text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in range }
                ?: throw IllegalArgumentException("请检查${label}。")
        }
        val details = copy(stage = Stage.PLAN, heightCm = number(height, 50.0..260.0, "身高"),
            weightKg = number(weight, 20.0..500.0, "体重"), fatPercent = number(fat, 3.0..65.0, "体脂率"))
        require(details.facts().isNotEmpty()) { "可以填写一项，或点跳过。" }
        return details
    }
}

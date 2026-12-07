package app.chompass.ui.coach

internal data class MealGuidancePreview(val text: String, val hasMore: Boolean)

internal fun mealGuidancePreview(value: String): MealGuidancePreview {
    val guidance = value.trim()
    if (guidance.isEmpty()) return MealGuidancePreview("", false)
    val sentences = Regex("(?<=[。！？!?])|\\r?\\n+")
        .split(guidance)
        .map(String::trim)
        .filter(String::isNotEmpty)
    var preview = sentences.take(2).joinToString(" ")
    val hasMore = sentences.size > 2 || preview.length > 120
    if (preview.length > 120) preview = preview.take(120).trimEnd()
    return MealGuidancePreview(if (hasMore) "$preview…" else preview, hasMore)
}

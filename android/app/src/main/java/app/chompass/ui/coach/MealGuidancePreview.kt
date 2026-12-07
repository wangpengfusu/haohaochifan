package app.chompass.ui.coach

internal data class MealGuidancePreview(val text: String, val hasMore: Boolean)

internal fun mealGuidancePreview(
    value: String,
    sentenceLimit: Int = 2,
    characterLimit: Int = 120,
): MealGuidancePreview {
    val guidance = value.trim()
    if (guidance.isEmpty()) return MealGuidancePreview("", false)
    val sentences = Regex("(?<=[。！？!?])|\\r?\\n+")
        .split(guidance)
        .map(String::trim)
        .filter(String::isNotEmpty)
    var preview = sentences.take(sentenceLimit).joinToString(" ")
    val hasMore = sentences.size > sentenceLimit || preview.length > characterLimit
    if (preview.length > characterLimit) preview = preview.take(characterLimit).trimEnd()
    return MealGuidancePreview(if (hasMore) "$preview…" else preview, hasMore)
}

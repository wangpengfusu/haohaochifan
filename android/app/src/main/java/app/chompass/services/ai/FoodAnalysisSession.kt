package app.chompass.services.ai

import app.chompass.models.AiProfile
import app.chompass.models.FoodEntry
import app.chompass.models.GapGroup
import app.chompass.models.ResolvedDayTargets
import app.chompass.models.UserProfile

interface FoodAnalysisSession {
    suspend fun suggestMealWhatIf(
        entry: FoodEntry,
        dayEntries: List<FoodEntry>,
        profile: UserProfile,
        weightMetric: Boolean,
        resolved: ResolvedDayTargets? = null,
    ): String

    suspend fun analyzeText(
        description: String,
        /** One-off profile override (queue "Run with…"); null = active profile. */
        profileOverride: AiProfile? = null,
        onProgress: (FoodAnalysisProgress) -> Unit = {},
    ): FoodAnalysis

    suspend fun fillEntry(
        entry: FoodEntry,
        onProgress: (FoodAnalysisProgress) -> Unit = {},
        focus: Set<GapGroup> = GapGroup.entries.toSet(),
    ): FoodAnalysis

    suspend fun reestimateEntry(
        entry: FoodEntry,
        onProgress: (FoodAnalysisProgress) -> Unit = {},
    ): FoodAnalysis

    suspend fun analyzeAuto(
        imageBytes: ByteArray,
        onProgress: (FoodAnalysisProgress) -> Unit = {},
    ): FoodAnalysis

    suspend fun analyzeFood(
        imageBytes: ByteArray,
        description: String? = null,
        singleIngredient: Boolean = false,
        confirmedPortionGrams: Double? = null,
        /** One-off profile override (queue "Run with…"); null = active profile. */
        profileOverride: AiProfile? = null,
        onProgress: (FoodAnalysisProgress) -> Unit = {},
    ): FoodAnalysis

    suspend fun analyzeFood(
        imageBytesList: List<ByteArray>,
        description: String? = null,
        singleIngredient: Boolean = false,
        confirmedPortionGrams: Double? = null,
        /** One-off profile override (queue "Run with…"); null = active profile. */
        profileOverride: AiProfile? = null,
        onProgress: (FoodAnalysisProgress) -> Unit = {},
    ): FoodAnalysis
}

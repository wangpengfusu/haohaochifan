package app.chompass.ui.onboarding

import app.chompass.models.ActivityLevel
import app.chompass.models.AIProvider
import app.chompass.models.DietMode
import app.chompass.models.Gender
import app.chompass.models.InstantSerializer
import app.chompass.models.KetoCarbMode
import app.chompass.models.LocalDateSerializer
import app.chompass.models.WeightGoal
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate

// Stored drafts retain their original serialized step names and field defaults.
@Serializable
enum class OnboardingStep {
    WELCOME, GENDER, BIRTHDAY, HEIGHT_WEIGHT, BODY_FAT,
    ACTIVITY, GOAL, DIET_MODE, GOAL_WEIGHT, GOAL_SPEED,
    NOTIFICATIONS, HEALTH_CONNECT, HOME_LOOK, PROVIDER,
    BUILDING_PLAN, PLAN_READY, DISCLAIMERS
}

@Serializable
data class OnboardingDraft(
    val step: OnboardingStep,
    val gender: Gender,
    @Serializable(with = LocalDateSerializer::class)
    val birthday: LocalDate,
    val heightCm: Int,
    val weightKg: Double,
    val bodyFatPercentage: Double? = null,
    @Serializable(with = InstantSerializer::class)
    val bodyFatUpdatedAt: Instant? = null,
    val goalBodyFatPercentage: Double? = null,
    val activity: ActivityLevel,
    val goal: WeightGoal,
    val dietMode: DietMode,
    val ketoCarbMode: KetoCarbMode,
    val ketoCarbManualTarget: Int? = null,
    val goalWeightKg: Double,
    val weeklyChangeKg: Double,
    val notificationsEnabled: Boolean,
    val ongoingSummaryEnabled: Boolean = false,
    val healthConnectEnabled: Boolean,
    val aiProvider: AIProvider,
    val aiModel: String,
    val customCalories: Int? = null,
    val customProtein: Int? = null,
    val customCarbs: Int? = null,
    val customFat: Int? = null,
    val genderConfirmed: Boolean = false,
    val birthdayConfirmed: Boolean = false,
    val heightConfirmed: Boolean = false,
    val weightConfirmed: Boolean = false,
    val activityConfirmed: Boolean = false,
    val goalConfirmed: Boolean = false,
    val goalWeightConfirmed: Boolean = false,
)

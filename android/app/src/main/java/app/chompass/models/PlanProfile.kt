package app.chompass.models

fun PlanNutrition.applyTo(profile: UserProfile) = profile.copy(
    customCalories = calories, customProtein = proteinG, customCarbs = carbsG, customFat = fatG,
    proteinTargetMode = ProteinTargetMode.GRAMS_PER_DAY, proteinGramsPerKg = null,
    autoBalanceMacro = null, goalSource = GoalSource.MANUAL,
    macroPlan = profile.macroPlan?.copy(enabled = false),
)

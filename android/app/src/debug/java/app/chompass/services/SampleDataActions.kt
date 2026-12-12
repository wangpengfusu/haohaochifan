package app.chompass.services

import android.util.Log
import app.chompass.AppContainer
import app.chompass.DebugIntentActions

internal class SampleDataActions(private val container: AppContainer) {
    private val seeder = TestDataSeeder(container)
    val seeding = seeder.seeding

    suspend fun run(actions: DebugIntentActions) {
        if (actions.seedFull) {
            seeder.seedFullyUtilized(
                keto = actions.seedKetoSettings,
                busyHome = actions.seedBusyHome,
                macroCycle = actions.seedFullMacroCycle,
                goalPhases = actions.seedGoalPhases,
            )
        } else {
            if (actions.seedTestData) seeder.seedYear()
            if (actions.seedBodyMetrics) seeder.seedBodyMetrics()
            if (actions.seedBodyMetricsTwoYears) seeder.seedTwoYearsBodyMetrics()
            if (actions.seedKetoSettings) seeder.seedKetoSettings()
            if (actions.seedMacroCycle) {
                runCatching { seeder.seedMacroCycle() }
                    .onFailure { Log.e("Chompass", "seedMacroCycle failed", it) }
            }
            if (actions.seedGoalPhases) {
                runCatching { seeder.seedGoalPhases() }
                    .onFailure { Log.e("Chompass", "seedGoalPhases failed", it) }
            }
        }
        if (actions.seedAnalysisQueue) {
            runCatching { seeder.seedAnalysisQueue() }
                .onFailure { Log.e("Chompass", "seedAnalysisQueue failed", it) }
        }
        if (actions.seedGapFixture) {
            runCatching { seeder.seedGapFixture() }
                .onFailure { Log.e("Chompass", "seedGapFixture failed", it) }
        }
        if (actions.defectGroups.isNotEmpty()) {
            runCatching { seeder.seedDefects(actions.defectGroups) }
                .onFailure { Log.e("Chompass", "seedDefects failed", it) }
        }
        if (actions.seedProfileVariant.isNotEmpty()) {
            runCatching { seeder.seedProfileVariant(actions.seedProfileVariant) }
                .onFailure { Log.e("Chompass", "seedProfileVariant failed", it) }
        }
        if (actions.resetFillMissingBanner) {
            container.prefs.setFillMissingBannerShown(0L)
            container.prefs.setFillMissingBannerDisabled(false)
        }
        if (actions.seedActiveCalories) {
            runCatching { seeder.seedActiveCalories(actions.activeTodayOverride) }
                .onFailure { Log.e("Chompass", "seedActiveCalories failed", it) }
        }
        if (actions.setGaugeMode.isNotEmpty()) {
            runCatching { seeder.setGaugeMode(actions.setGaugeMode) }
                .onFailure { Log.e("Chompass", "setGaugeMode failed", it) }
        }
        if (actions.setShowSteps) seeder.setShowSteps(true)
        actions.setShowActiveCalories?.let {
            runCatching { seeder.setShowActiveCalories(it) }
                .onFailure { Log.e("Chompass", "setShowActiveCalories failed", it) }
        }
        if (actions.clearDebugActivity) {
            runCatching { seeder.clearDebugActivity() }
                .onFailure { Log.e("Chompass", "clearDebugActivity failed", it) }
        }
        actions.setShowRestingShade?.let { seeder.setShowRestingShade(it) }
        if (actions.seedOverGoal) seeder.seedOverGoal()
        if (actions.restoreRealData) seeder.restore()
    }
}

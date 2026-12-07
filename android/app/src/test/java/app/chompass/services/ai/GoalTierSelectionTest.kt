package app.chompass.services.ai

import android.app.Application
import app.chompass.data.PreferencesStore
import app.chompass.models.AIProvider
import app.chompass.models.Bailian
import app.chompass.models.FoodEntry
import app.chompass.models.FoodSource
import app.chompass.models.UserProfile
import app.chompass.models.WeightEntry
import app.chompass.services.WeightAnalysisService
import app.chompass.services.ondevice.OnDeviceLlmGateway
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.runBlocking
import androidx.datastore.preferences.core.edit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** SMART/SAFE goal prompts remain covered; historical provider selections cannot enable fallback. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class GoalTierSelectionTest {
    private lateinit var server: MockWebServer
    private lateinit var prefs: PreferencesStore
    private lateinit var transport: BailianMockTransport

    private val goalJson = """{"calories":1980,"protein":136,"carbs":257,"fat":45,"reason":"test"}"""

    /** Weight series in the past so any test-JVM zone keeps the same local dates. */
    private val weights = listOf(
        WeightEntry(date = Instant.parse("2026-08-01T12:00:00Z"), weightKg = 76.4),
        WeightEntry(date = Instant.parse("2026-08-05T12:00:00Z"), weightKg = 76.2),
    )
    private val foods = listOf(
        FoodEntry(
            name = "test", calories = 2290, protein = 100.0, carbs = 200.0, fat = 50.0,
            source = FoodSource.MANUAL, timestamp = Instant.parse("2026-08-14T12:00:00Z"),
        ),
    )

    private fun profile() = UserProfile(heightCm = 178.0, weightKg = 76.0)

    /** Thin but present forecast: aggregates exist, but the empirical gate withholds. */
    private fun thinForecast(): app.chompass.services.WeightForecast {
        val zone = java.time.ZoneId.systemDefault()
        val now = Instant.now()
        val today = now.atZone(zone).toLocalDate()
        val entries = listOf(
            WeightEntry(date = now.minus(4, ChronoUnit.DAYS), weightKg = 76.0),
            WeightEntry(date = now, weightKg = 76.2),
        )
        val dayFoods = listOf(
            FoodEntry(
                name = "test", calories = 2290, protein = 100.0, carbs = 200.0, fat = 50.0,
                source = FoodSource.MANUAL, timestamp = today.minusDays(1).atStartOfDay(zone).toInstant(),
            ),
            FoodEntry(
                name = "test", calories = 2290, protein = 100.0, carbs = 200.0, fat = 50.0,
                source = FoodSource.MANUAL, timestamp = today.minusDays(2).atStartOfDay(zone).toInstant(),
            ),
        )
        return WeightAnalysisService.compute(entries, dayFoods, profile(), now = now, zone = zone)
    }

    private fun newService(
        onDeviceGateway: OnDeviceLlmGateway? = null,
        onDeviceModelDownloaded: ((String) -> Boolean)? = null,
    ): FoodAnalysisService =
        FoodAnalysisService(
            prefs = prefs,
            okHttp = transport.client,
            providerDirectory = { transport.directory },
            onDeviceGateway = onDeviceGateway,
            onDeviceModelDownloaded = onDeviceModelDownloaded,
            keyLookup = { "test-key" },
        )

    private fun completion(text: String): String = JSONObject().put("choices", JSONArray().put(
        JSONObject().put("message", JSONObject().put("content", text)).put("finish_reason", "stop"),
    )).toString()

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        transport = BailianMockTransport(server)
        prefs = PreferencesStore(RuntimeEnvironment.getApplication())
        runBlocking { prefs.dataStore.edit { it.clear() } }
    }

    @After fun tearDown() {
        server.shutdown()
        runBlocking { prefs.dataStore.edit { it.clear() } }
    }

    @Test
    fun cloudPrimary_receivesSmartPromptWithRawSeries_andReportsTier() = runBlocking {
        val service = newService()
        server.enqueue(MockResponse().setResponseCode(200).setBody(completion(goalJson)))

        val result = service.calculateGoals(
            profile(), thinForecast(), heightMetric = true, weightMetric = true,
            weights = weights, foods = foods,
        )

        val request = server.takeRequest()
        val body = request.body.readUtf8()
        assertTrue("SMART prompt must include the raw weigh-in series", body.contains("RAW WEIGH-INS"))
        assertTrue("raw series must carry date + weight", body.contains("2026-08-01: 76.4"))
        assertTrue("SMART prompt must include the intake table", body.contains("RAW INTAKE, last 14 days"))
        assertTrue("intake table must carry day + kcal", body.contains("2026-08-14: 2290"))
        assertTrue("implied maintenance must be shown and labeled as an estimate", body.contains("ROUGH estimate"))
        assertTrue("SMART prompt must carry noise guidance", body.contains("NOISE GUIDANCE"))
        assertEquals(GoalRecalcTier.SMART, result.tier)
        assertEquals(AIProvider.CUSTOM_OPENAI, result.provider)
        assertFalse("no fallback fired", result.fallbackFired)
    }

    @Test
    fun legacyOnDeviceSelection_stillUsesBailianSmartPrompt() = runBlocking {
        prefs.setSelectedAIProvider(AIProvider.ON_DEVICE)
        prefs.setSelectedAIModel("gemma-4-E2B-it")
        server.enqueue(MockResponse().setBody(completion(goalJson)))
        var downloadChecks = 0
        val result = newService(onDeviceModelDownloaded = { downloadChecks++; true }).calculateGoals(
            profile(), thinForecast(), heightMetric = true, weightMetric = true, weights = weights, foods = foods,
        )
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(Bailian.DEFAULT_MODEL, body.getString("model"))
        assertTrue(body.toString().contains("RAW WEIGH-INS"))
        assertEquals(GoalRecalcTier.SMART, result.tier)
        assertEquals(AIProvider.CUSTOM_OPENAI, result.provider)
        assertFalse(result.fallbackFired)
        assertEquals("on-device readiness is never consulted", 0, downloadChecks)
    }

    @Test
    fun staleOnDeviceFallback_cannotAnswerAfterBailianFailure() = runBlocking {
        prefs.setFallbackEnabled(true)
        prefs.setSelectedFallbackProvider(AIProvider.ON_DEVICE)
        prefs.setSelectedFallbackModel("gemma-4-E2B-it")
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"boom"}}"""))
        var downloadChecks = 0
        val error = runCatching {
            newService(onDeviceModelDownloaded = { downloadChecks++; true }).calculateGoals(
                profile(), thinForecast(), heightMetric = true, weightMetric = true, weights = weights, foods = foods,
            )
        }.exceptionOrNull()
        assertTrue("the API failure must propagate: $error", error is AiError.Api)
        assertEquals(1, server.requestCount)
        assertEquals(0, downloadChecks)
        assertTrue(server.takeRequest().body.readUtf8().contains("RAW WEIGH-INS"))
    }

    @Test
    fun unsupportedSmallModel_isNormalizedBeforeGoalTierSelection() = runBlocking {
        prefs.setSelectedAIModel("gemini-3.5-flash-lite")
        server.enqueue(MockResponse().setBody(completion(goalJson)))
        val result = newService().calculateGoals(
            profile(), thinForecast(), heightMetric = true, weightMetric = true, weights = weights, foods = foods,
        )
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(Bailian.DEFAULT_MODEL, body.getString("model"))
        assertTrue(body.toString().contains("RAW WEIGH-INS"))
        assertEquals(GoalRecalcTier.SMART, result.tier)
        assertFalse(result.fallbackFired)
    }

    @Test
    fun historicalSmallModelClassifier_remainsUsableByProtocolLayer() {
        assertTrue(isSmallCloudModel("gemini-3.5-flash-lite"))
        assertFalse(isSmallCloudModel(Bailian.DEFAULT_MODEL))
        assertFalse(isSmallCloudModel("qwen4-max"))
    }

    @Test
    fun forcedSafeTier_cloudLegReceivesSafePrompt_andEnforcesSnap() = runBlocking {
        val service = newService()
        service.goalTierOverrideForTest = GoalRecalcTier.SAFE
        server.enqueue(MockResponse().setResponseCode(200).setBody(completion(goalJson)))

        val result = service.calculateGoals(
            profile(), thinForecast(), heightMetric = true, weightMetric = true,
            weights = weights, foods = foods,
        )

        val body = server.takeRequest().body.readUtf8()
        assertFalse("forced SAFE must withhold the raw series", body.contains("RAW WEIGH-INS"))
        assertTrue("forced SAFE must carry the thin-data gate", body.contains("too thin"))
        assertEquals(GoalRecalcTier.SAFE, result.tier)
        assertEquals(AIProvider.CUSTOM_OPENAI, result.provider)
        assertEquals("SAFE enforcement must snap thin data to the formula anchor", profile().dailyCalories, result.calories)
    }
}

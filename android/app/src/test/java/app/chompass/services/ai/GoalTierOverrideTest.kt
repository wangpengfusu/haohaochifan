package app.chompass.services.ai

import android.app.Application
import app.chompass.data.GoalRecalcTierOverride
import app.chompass.data.PreferencesStore
import app.chompass.models.AIProvider
import app.chompass.models.Bailian
import androidx.datastore.preferences.core.edit
import app.chompass.models.FoodEntry
import app.chompass.models.FoodSource
import app.chompass.models.UserProfile
import app.chompass.models.WeightEntry
import app.chompass.services.WeightAnalysisService
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.runBlocking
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

/** Goal prompt overrides still apply within the fixed Bailian channel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class GoalTierOverrideTest {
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

    private fun newService(): FoodAnalysisService =
        FoodAnalysisService(
            prefs = prefs,
            okHttp = transport.client,
            providerDirectory = { transport.directory },
            keyLookup = { "test-key" },
        )

    private fun completion(text: String): String {
        val choice = JSONObject()
            .put("message", JSONObject().put("content", text))
            .put("finish_reason", "stop")
        return JSONObject().put("choices", JSONArray().put(choice)).toString()
    }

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
    fun auto_usesSmartForBailianDefault() = runBlocking {
        prefs.setSelectedAIProvider(AIProvider.CUSTOM_OPENAI)
        prefs.setSelectedAIModel(Bailian.DEFAULT_MODEL)
        val service = newService()
        server.enqueue(MockResponse().setResponseCode(200).setBody(completion(goalJson)))

        val result = service.calculateGoals(
            profile(), thinForecast(), heightMetric = true, weightMetric = true,
            weights = weights, foods = foods,
        )

        val request = server.takeRequest()
        assertEquals("/compatible-mode/v1/chat/completions", request.path)
        val body = request.body.readUtf8()
        assertEquals(Bailian.DEFAULT_MODEL, JSONObject(body).getString("model"))
        assertTrue(
            "Bailian default must receive the SMART prompt",
            body.contains("RAW INTAKE, last 14 days"),
        )
        assertEquals(GoalRecalcTier.SMART, result.tier)
    }

    @Test
    fun safeOverrideForcesCompactPrompt() = runBlocking {
        prefs.setSelectedAIProvider(AIProvider.CUSTOM_OPENAI)
        prefs.setSelectedAIModel(Bailian.DEFAULT_MODEL)
        prefs.setGoalRecalcTier(GoalRecalcTierOverride.SAFE)
        val service = newService()
        server.enqueue(MockResponse().setResponseCode(200).setBody(completion(goalJson)))

        val result = service.calculateGoals(
            profile(), thinForecast(), heightMetric = true, weightMetric = true,
            weights = weights, foods = foods,
        )

        val request = server.takeRequest()
        assertEquals("/compatible-mode/v1/chat/completions", request.path)
        val body = request.body.readUtf8()
        assertEquals(Bailian.DEFAULT_MODEL, JSONObject(body).getString("model"))
        assertFalse("forced SAFE must withhold the intake table", body.contains("RAW INTAKE"))
        assertTrue("forced SAFE must carry the thin-data gate", body.contains("too thin"))
        assertEquals(GoalRecalcTier.SAFE, result.tier)
    }

    @Test
    fun smartOverride_survivesStaleSmallModelSelection() = runBlocking {
        prefs.setSelectedAIProvider(AIProvider.GEMINI)
        prefs.setSelectedAIModel("gemini-3.5-flash-lite")
        prefs.setGoalRecalcTier(GoalRecalcTierOverride.SMART)
        val service = newService()
        server.enqueue(MockResponse().setResponseCode(200).setBody(completion(goalJson)))

        val result = service.calculateGoals(
            profile(), thinForecast(), heightMetric = true, weightMetric = true,
            weights = weights, foods = foods,
        )

        val request = server.takeRequest()
        assertEquals("/compatible-mode/v1/chat/completions", request.path)
        val body = request.body.readUtf8()
        assertEquals(Bailian.DEFAULT_MODEL, JSONObject(body).getString("model"))
        assertTrue(
            "SMART override must apply after the stale model is normalized",
            body.contains("RAW INTAKE, last 14 days"),
        )
        assertEquals(GoalRecalcTier.SMART, result.tier)
    }
}

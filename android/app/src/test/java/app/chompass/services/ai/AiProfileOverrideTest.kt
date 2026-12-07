package app.chompass.services.ai

import android.app.Application
import androidx.datastore.preferences.core.edit
import app.chompass.data.PreferencesStore
import app.chompass.models.AiProfile
import app.chompass.models.AIProvider
import app.chompass.models.Bailian
import app.chompass.models.ServingUnitInferenceMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

/** Old Run-with/fallback settings must never redirect the fixed channel or its credential. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AiProfileOverrideTest {
    private lateinit var server: MockWebServer
    private lateinit var transport: BailianMockTransport
    private lateinit var prefs: PreferencesStore
    private lateinit var foreign: AiProfile
    private val keyLookups = mutableListOf<UUID>()

    private fun response(): MockResponse {
        val meal = """{"name":"Chicken bowl","calories":540,"protein":42.0,"carbs":60.0,"fat":0.0,"serving_size_grams":400.0,"emoji":"🍲","fiber":4.0,"constituents":[{"name":"chicken and rice","calories":540,"protein":42.0,"carbs":60.0,"fat":0.0,"serving_size_grams":400.0}],"unit_options":[]}"""
        val choice = JSONObject().put("delta", JSONObject().put("content", meal)).put("finish_reason", "stop")
        return MockResponse().setBody("data: " + JSONObject().put("choices", JSONArray().put(choice)) + "\n\n")
    }

    private fun service() = FoodAnalysisService(
        prefs = prefs, okHttp = transport.client, providerDirectory = { transport.directory },
        keyLookup = { profile ->
            keyLookups += profile.id
            if (profile.id == Bailian.PROFILE_ID) "bailian-test-key" else "foreign-test-key"
        },
        inferenceModeForTest = ServingUnitInferenceMode.GRAMS_ONLY,
    )

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        transport = BailianMockTransport(server)
        prefs = PreferencesStore(RuntimeEnvironment.getApplication())
        keyLookups.clear()
        foreign = Bailian.profile().copy(id = UUID.randomUUID(), name = "Old foreign profile",
            provider = AIProvider.OPENROUTER, baseUrl = "https://foreign.example/v1", model = "foreign-model")
        runBlocking {
            prefs.dataStore.edit { it.clear() }
            prefs.mutateProfiles { it += Bailian.profile().copy(model = "qwen4-max"); it += foreign }
            prefs.setActiveAiProfileId(foreign.id.toString())
            prefs.setMealConstituentsEnabled(true)
        }
    }

    @After fun tearDown() {
        server.shutdown()
        runBlocking { prefs.dataStore.edit { it.clear() } }
    }

    @Test fun override_usesFixedEndpointModelAndCredentialSlot() = runBlocking {
        server.enqueue(response())
        val result = service().analyzeText("chicken and rice", profileOverride = foreign)
        assertEquals(540, result.calories)
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("/compatible-mode/v1/chat/completions", request.path)
        assertEquals("Bearer bailian-test-key", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("qwen4-max", body.getString("model"))
        assertFalse(body.getBoolean("enable_thinking"))
        assertEquals(listOf(Bailian.PROFILE_ID), keyLookups)
        assertEquals(Bailian.PROFILE_ID, prefs.activeAiProfile.first()?.id)
    }

    @Test fun fallbackPointingAtFixedProfile_cannotRetryAnApiError() = runBlocking {
        prefs.setFallbackEnabled(true)
        prefs.setFallbackAiProfileId(Bailian.PROFILE_ID.toString())
        assertApiErrorWithoutFallback()
    }

    @Test fun staleForeignFallback_neverReceivesRequestOrKeyLookup() = runBlocking {
        prefs.setFallbackEnabled(true)
        prefs.setFallbackAiProfileId(foreign.id.toString())
        assertApiErrorWithoutFallback()
    }

    @Test fun explicitForeignOverride_failureCannotUseLegacyFallback() = runBlocking {
        prefs.setFallbackEnabled(true)
        prefs.setFallbackAiProfileId(foreign.id.toString())
        assertApiErrorWithoutFallback(foreign)
    }

    private suspend fun assertApiErrorWithoutFallback(override: AiProfile? = null) {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"boom"}}"""))
        val error = runCatching { service().analyzeText("chicken and rice", profileOverride = override) }.exceptionOrNull()
        assertTrue("original API error must propagate: $error", error is AiError.Api)
        assertEquals(1, server.requestCount)
        assertEquals(listOf(Bailian.PROFILE_ID), keyLookups)
        assertFalse(prefs.fallbackEnabled.first())
        assertNull(prefs.fallbackAiProfile.first())
    }
}

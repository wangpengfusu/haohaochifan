package app.chompass.services.ai

import android.app.Application
import app.chompass.data.PreferencesStore
import app.chompass.models.Bailian
import app.chompass.models.AIProvider
import app.chompass.models.UserProfile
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

/** The public Coach always sends Bailian's thinking-disabled protocol, even
 * when legacy settings attempt to choose a provider/model. Retained OpenAI
 * protocol decisions are covered separately as pure request configuration. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class OpenAiCoachReasoningEffortTest {
    private lateinit var prefs: PreferencesStore
    private lateinit var server: MockWebServer
    private lateinit var transport: BailianMockTransport

    @Before
    fun setUp() {
        prefs = PreferencesStore(RuntimeEnvironment.getApplication())
        server = MockWebServer()
        server.start()
        transport = BailianMockTransport(server)
        runBlocking {
            prefs.setAiFeaturesEnabled(true)
            prefs.setFallbackEnabled(false)
            prefs.setSelectedAIModel(Bailian.DEFAULT_MODEL)
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
        // PreferencesStore wraps a process-wide DataStore singleton: restore
        // every pref this class mutates so later suites see pristine state.
        runBlocking {
            prefs.setSelectedAIModel(Bailian.DEFAULT_MODEL)
            prefs.setFallbackEnabled(false)
            prefs.setCustomBaseUrl(AIProvider.OPENAI, null)
            prefs.setCustomBaseUrl(AIProvider.OPENROUTER, null)
            prefs.setCustomBaseUrl(AIProvider.CUSTOM_OPENAI, null)
        }
    }

    private fun completion(text: String = "ok"): String {
        val choice = JSONObject()
            .put("message", JSONObject().put("content", text))
            .put("finish_reason", "stop")
        return JSONObject().put("choices", JSONArray().put(choice)).toString()
    }

    /** Runs one Coach turn against [server] and returns the request body it sent. */
    private fun coachBody(provider: AIProvider, model: String): JSONObject = runBlocking {
        prefs.setSelectedAIProvider(provider)
        prefs.setSelectedAIModel(model)
        if (provider != AIProvider.OPENAI) {
            prefs.setCustomBaseUrl(provider, server.url("/").toString())
        }
        server.enqueue(MockResponse().setBody(completion()))
        ChatService(
            prefs = prefs,
            foodAnalysisService = FoodAnalysisService(prefs = prefs, keyLookup = { "test-key" }),
            keyLookup = { "test-key" },
            okHttp = transport.client,
            providerDirectory = { transport.directory },
        ).sendMessage(
            history = emptyList(),
            newUserMessage = "how many calories today?",
            profile = UserProfile(),
            weights = emptyList(),
            bodyFats = emptyList(),
            foods = emptyList(),
            heightMetric = true,
            weightMetric = true,
        )
        JSONObject(server.takeRequest().body.readUtf8())
    }

    private fun assertBailianBody(body: JSONObject) {
        assertEquals(Bailian.DEFAULT_MODEL, body.getString("model"))
        assertFalse(body.getBoolean("enable_thinking"))
        assertTrue(body.has("tools"))
        assertTrue(body.has("max_tokens"))
        assertFalse(body.has("reasoning_effort"))
        assertFalse(body.has("reasoning"))
    }

    @Test
    fun legacyGpt6Selection_sendsFixedBailianProtocol() {
        assertBailianBody(coachBody(AIProvider.OPENAI, "gpt-6-luna"))
    }

    @Test
    fun legacyGpt56Selection_sendsFixedBailianProtocol() {
        assertBailianBody(coachBody(AIProvider.OPENAI, "gpt-5.6-sol"))
    }

    @Test
    fun legacyGpt4Selection_sendsFixedBailianProtocol() {
        assertBailianBody(coachBody(AIProvider.OPENAI, "gpt-4o-mini"))
    }

    @Test
    fun unlistedLegacyModel_sendsFixedBailianProtocol() {
        assertBailianBody(coachBody(AIProvider.OPENAI, "gpt-6-nebula"))
    }

    @Test
    fun legacyOpenRouterSelection_doesNotAddReasoningObject() {
        assertBailianBody(coachBody(AIProvider.OPENROUTER, "gpt-6-luna"))
    }

    @Test
    fun retainedOfficialOpenAiToolProtocol_keepsCuratedReasoningRules() {
        assertEquals("none", OpenAICompatibleClient.openAiToolReasoningEffort("gpt-6-luna"))
        assertEquals("none", OpenAICompatibleClient.openAiToolReasoningEffort("gpt-5.6-sol"))
        assertEquals(null, OpenAICompatibleClient.openAiToolReasoningEffort("gpt-4o-mini"))
        assertEquals(null, OpenAICompatibleClient.openAiToolReasoningEffort("gpt-6-nebula"))
    }
}

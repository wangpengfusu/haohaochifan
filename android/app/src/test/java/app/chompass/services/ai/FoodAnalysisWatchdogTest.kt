package app.chompass.services.ai

import android.app.Application
import app.chompass.data.PreferencesStore
import app.chompass.models.Bailian
import app.chompass.models.AIProvider
import app.chompass.services.ondevice.ModelCatalog
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * Codeberg #25: a provider stream that trickles (chunks inside the per-read
 * timeout) or stalls must never leave the review sheet busy forever. The
 * wall-clock watchdog caps the whole attempt chain, recovers a parseable
 * partial, and skips the fallback once content already streamed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class FoodAnalysisWatchdogTest {
    private lateinit var server: MockWebServer
    private lateinit var prefs: PreferencesStore
    private lateinit var transport: BailianMockTransport

    private val foodJson = """
      {"name":"Eggs","calories":232,"protein":19.0,"carbs":1.5,"fat":16.0,"serving_size_grams":150.0,"emoji":"🥚","unit_options":[]}
    """.trimIndent()

    private fun sse(text: String): String {
        val chunk = JSONObject().put("choices", JSONArray().put(
            JSONObject().put("delta", JSONObject().put("content", text)),
        ))
        return "data: $chunk\n\n"
    }

    private fun errorJson(message: String): String =
        """{"error":{"message":"$message"}}"""

    private fun newService(
        watchdogSeconds: Int = 1,
        onDeviceModelDownloaded: ((String) -> Boolean)? = null,
    ): FoodAnalysisService =
        FoodAnalysisService(
            prefs = prefs,
            okHttp = transport.client,
            providerDirectory = { transport.directory },
            watchdogSecondsOverride = watchdogSeconds,
            onDeviceModelDownloaded = onDeviceModelDownloaded,
            keyLookup = { "test-key" },
        )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        prefs = PreferencesStore(RuntimeEnvironment.getApplication())
        transport = BailianMockTransport(server, OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS).build())
        runBlocking {
            prefs.setSelectedAIModel(Bailian.DEFAULT_MODEL)
            prefs.setFallbackEnabled(false)
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    // --- pure cap ---

    @Test
    fun watchdogMillis_isAtLeastTwoMinutesAndScalesWithReadTimeout() {
        assertEquals(120_000L, FoodAnalysisService.analysisWatchdogMillis(30))
        assertEquals(180_000L, FoodAnalysisService.analysisWatchdogMillis(90))
        assertEquals(600_000L, FoodAnalysisService.analysisWatchdogMillis(300))
    }

    // --- recovery from a stalled stream (empty snapshot → friendly timeout) ---

    @Test
    fun stalledStream_throwsFriendlyTimeout() {
        // The server accepts the socket but stalls before writing any byte
        // (STALL_SOCKET_AT_START sleeps ~1s) — bounded by the 1s watchdog,
        // so the whole attempt chain times out with a friendly error.
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setSocketPolicy(SocketPolicy.STALL_SOCKET_AT_START)
                .setBody(sse(foodJson))
        )
        val ex = runCatching { runBlocking { newService(watchdogSeconds = 1).analyzeText("eggs") } }.exceptionOrNull()
        assertTrue("expected AiError.Timeout, got $ex", ex is AiError.Timeout)
    }

    @Test
    fun recoverFromStalledStream_returnsText_whenSnapshotParses() {
        val assembler = FoodPartialJsonAssembler()
        // The assembler buffer holds the raw model text (the SSE wrapper was
        // already stripped by the streaming client), so the snapshot is the
        // food JSON itself.
        assembler.push(foodJson)
        assertEquals(foodJson, FoodAnalysisService.recoverFromStalledStream(assembler))
    }

    @Test
    fun recoverFromStalledStream_throwsTimeout_whenSnapshotIsIncomplete() {
        val assembler = FoodPartialJsonAssembler()
        assembler.push("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{\\\"name\\\":\\\"Eggs\\\"")
        try {
            FoodAnalysisService.recoverFromStalledStream(assembler)
            fail("expected AiError.Timeout")
        } catch (e: AiError.Timeout) {
            // expected
        }
    }

    @Test
    fun recoverFromStalledStream_throwsTimeout_whenSnapshotIsBlank() {
        val assembler = FoodPartialJsonAssembler()
        try {
            FoodAnalysisService.recoverFromStalledStream(assembler)
            fail("expected AiError.Timeout")
        } catch (e: AiError.Timeout) {
            // expected
        }
    }

    // --- fallback behavior ---

    @Test
    fun midStreamFailure_legacyFallbackSetting_cannotLeaveBailian() {
        runBlocking {
            prefs.setFallbackEnabled(true)
            prefs.setFallbackCustomBaseUrl(AIProvider.GEMINI, server.url("/").toString())
            // These legacy settings cannot replace the fixed primary or add
            // another provider. Assert every attempted request uses Bailian.
            prefs.setSelectedAIModel("gemini-3.8-flash")
        }
        // Response 1: SSE stream cuts off mid-body after the full JSON line.
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                .setBody(sse(foodJson) + "x".repeat(200_000))
        )
        // Response 2: the client's internal non-streaming retry also fails.
        server.enqueue(MockResponse().setResponseCode(400).setBody(errorJson("boom")))

        val ex = runCatching { runBlocking { newService(watchdogSeconds = 5).analyzeText("eggs") } }.exceptionOrNull()
        assertTrue("expected an AiError, got $ex", ex is AiError)

        assertEquals(2, server.requestCount)
        val bodies = (0 until server.requestCount).map { JSONObject(server.takeRequest().body.readUtf8()) }
        bodies.forEach { assertEquals(Bailian.DEFAULT_MODEL, it.getString("model")) }
    }

    @Test
    fun legacyOnDeviceFallback_notDownloaded_preservesPrimaryApiError() {
        runBlocking {
            prefs.setFallbackEnabled(true)
            prefs.setSelectedFallbackProvider(AIProvider.ON_DEVICE)
            prefs.setSelectedFallbackModel(ModelCatalog.default.modelId)
        }
        // Primary fails before any content (400, not retried).
        server.enqueue(MockResponse().setResponseCode(400).setBody(errorJson("boom")))

        val ex = runCatching {
            runBlocking { newService(onDeviceModelDownloaded = { false }).analyzeText("eggs") }
        }.exceptionOrNull()

        assertTrue("expected primary API failure, got $ex", ex is AiError.Api)
        assertEquals(400, (ex as AiError.Api).httpStatus)
        // Only the primary attempt hit the wire — the fallback stayed unresolved.
        assertEquals(1, server.requestCount)
    }

    @Test
    fun legacyOnDeviceFallback_evenWhenDownloaded_remainsDisabled() {
        runBlocking {
            prefs.setFallbackEnabled(true)
            prefs.setSelectedFallbackProvider(AIProvider.ON_DEVICE)
            prefs.setSelectedFallbackModel(ModelCatalog.default.modelId)
        }
        // Primary fails before any content (400, not retried).
        server.enqueue(MockResponse().setResponseCode(400).setBody(errorJson("boom")))

        val ex = runCatching {
            runBlocking { newService(onDeviceModelDownloaded = { true }).analyzeText("eggs") }
        }.exceptionOrNull()

        // Public configuration cannot enable a fallback channel. Preserve the
        // primary API error even when an old on-device model is downloaded.
        assertTrue("expected primary API failure, got $ex", ex is AiError.Api)
        assertEquals(400, (ex as AiError.Api).httpStatus)
        assertEquals(1, server.requestCount)
    }
}

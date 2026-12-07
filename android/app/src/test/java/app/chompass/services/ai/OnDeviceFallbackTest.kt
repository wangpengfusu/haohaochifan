package app.chompass.services.ai

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import app.chompass.data.PreferencesStore
import androidx.datastore.preferences.core.edit
import app.chompass.services.ondevice.ModelCatalog
import app.chompass.services.ondevice.ModelDownloadManager
import app.chompass.services.ondevice.OnDeviceLlmEngine
import app.chompass.services.ondevice.OnDeviceLlmGateway
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/** The retained on-device gateway still honors explicit model ids and memory guards.
 * App-level automatic fallback is disabled by the fixed Bailian contract. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class OnDeviceFallbackTest {
    private lateinit var prefs: PreferencesStore
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private val foodJson = """
      {
        "name": "Pizza",
        "calories": 800,
        "protein": 30.0,
        "carbs": 90.0,
        "fat": 35.0,
        "serving_size_grams": 360.0,
        "unit_options": []
      }
    """.trimIndent()

    private class FakeEngine(private val onGenerate: (String) -> String) : OnDeviceLlmEngine {
        var visionCalls = 0
        var lastPrompt: String = ""
        override val visionEnabled: Boolean = true
        override suspend fun ensureLoaded(): Long = 0L
        override suspend fun generate(systemPrompt: String, userPrompt: String): String =
            error("photo analysis never sends text-only calls")
        override suspend fun generateWithImage(userPrompt: String, imageBytes: ByteArray, systemPrompt: String): String {
            visionCalls++
            lastPrompt = userPrompt
            return onGenerate(userPrompt)
        }
        override fun close() = Unit
    }

    @Before
    fun setUp() {
        // Robolectric reports armeabi-v7a; the app only supports arm64-v8a /
        // x86_64, so the capability gate would reject every model. Override so
        // the E4B-vs-E2B fallback test exercises real capability logic.
        ShadowBuild.setSupportedAbis(arrayOf("arm64-v8a", "x86_64"))
        prefs = PreferencesStore(app)
        runBlocking { prefs.dataStore.edit { it.clear() } }
        // isDownloaded() only checks existence — stub files suffice (no native load).
        listOf(ModelCatalog.E2B, ModelCatalog.E4B).forEach { stubModel(it) }
        // Free memory fits E2B vision but not E4B vision under the
        // device-scaled headroom (#46): 8 GiB total → 10% ≈ 0.8 GiB headroom,
        // so E2B needs ≈3.4 GiB and E4B ≈4.5 GiB. avail ≈3.85 GiB sits
        // between them — the reporter's #54 memory state.
        val mem = ActivityManager.MemoryInfo().apply {
            totalMem = 8L * 1024 * 1024 * 1024
            availMem = ModelCatalog.E2B.sizeBytes + 1_200L * 1024 * 1024
        }
        shadowOf(app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).setMemoryInfo(mem)
    }

    @After
    fun tearDown() {
        File(app.filesDir, "models").deleteRecursively()
        runBlocking { prefs.dataStore.edit { it.clear() } }
    }

    private fun stubModel(entry: app.chompass.services.ondevice.OnDeviceModelEntry) {
        val file = ModelDownloadManager(app).modelFile(entry)
        file.parentFile?.mkdirs()
        if (!file.exists()) file.writeBytes(byteArrayOf(1))
    }

    /** Explicit E2B dispatch remains possible after the E4B memory guard rejects a photo. */
    @Test
    fun gateway_explicitE2BWorksAfterE4BPhotoIsRejectedForLowMemory() = runBlocking {
        val engine = FakeEngine { foodJson }
        val paths = mutableListOf<String>()
        val gateway = OnDeviceLlmGateway(
            context = app,
            prefs = prefs,
            engineFactory = { modelPath, _, _, _ ->
                paths += modelPath
                engine
            },
        )
        val error = runCatching {
            gateway.generateWithImage("Analyze this food image", byteArrayOf(1, 2, 3), modelId = ModelCatalog.E4B.modelId)
        }.exceptionOrNull()
        assertTrue("E4B must fail before native load", error is AiError.OnDeviceLowMemory)
        assertTrue(paths.isEmpty())
        assertEquals(0, engine.visionCalls)

        val result = gateway.generateWithImage("Analyze this food image", byteArrayOf(1, 2, 3), modelId = ModelCatalog.E2B.modelId)
        assertEquals(foodJson, result)
        assertEquals("exactly one engine — explicitly requested E2B", 1, paths.size)
        assertTrue(
            "must load the E2B file, not the E4B primary",
            paths.single().endsWith(ModelCatalog.E2B.filename),
        )
        assertEquals("vision call must run on the requested engine", 1, engine.visionCalls)
        assertTrue("the photo prompt must reach the engine", engine.lastPrompt.contains("Analyze this food image"))
    }

    /** A missing smaller model is reported by the gateway; it never retries another model. */
    @Test fun gateway_missingRequestedModel_doesNotLoadAnyEngine() = runBlocking {
        ModelDownloadManager(app).modelFile(ModelCatalog.E2B).delete()
        val engine = FakeEngine { foodJson }
        var loads = 0
        val gateway = OnDeviceLlmGateway(app, prefs, engineFactory = { _, _, _, _ -> loads++; engine })
        val error = runCatching {
            gateway.generateWithImage("Analyze this food image", byteArrayOf(1, 2, 3), modelId = ModelCatalog.E2B.modelId)
        }.exceptionOrNull()
        assertTrue("missing model must be explicit: $error", error is AiError.OnDeviceModelNotDownloaded)
        assertEquals(0, loads)
        assertEquals(0, engine.visionCalls)
    }
}

package app.chompass.data

import androidx.datastore.preferences.core.edit
import app.chompass.models.AIProvider
import app.chompass.models.AiProfile
import app.chompass.models.Bailian
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

/** Timeout customization survives; profile overrides cannot restore a different channel or thinking. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class AiCallConfigProfileOverrideTest {
    private fun prefs() = PreferencesStore(RuntimeEnvironment.getApplication())
    @Before fun resetStores() { runBlocking { prefs().dataStore.edit { it.clear() } } }

    private suspend fun store(profile: AiProfile) {
        prefs().mutateProfiles { it.clear(); it += profile }
        prefs().setActiveAiProfileId(profile.id.toString())
    }

    @Test fun fixedProfileTimeout_overridesGlobalButThinkingStaysDisabled() = runBlocking {
        val p = prefs()
        p.setAiReadTimeoutSeconds(60)
        p.setOpenRouterReasoningEffort(OpenRouterReasoningEffort.LOW)
        store(Bailian.profile().copy(readTimeoutSeconds = 90, reasoningEffort = "high", geminiGoogleSearch = true))
        val cfg = p.aiCallConfig()
        assertEquals(90, cfg.aiReadTimeoutSeconds)
        assertEquals(OpenRouterReasoningEffort.DISABLED, cfg.reasoningEffort)
        assertEquals(DEFAULT_MAX_RESPONSE_TOKENS, cfg.maxResponseTokens)
        assertFalse(cfg.geminiGoogleSearch)
    }

    @Test fun nullProfileTimeout_fallsBackToGlobalWhileLegacyReasoningCannotEnableThinking() = runBlocking {
        val p = prefs()
        p.setAiReadTimeoutSeconds(60)
        p.setGeminiGoogleSearchEnabled(true)
        p.setOpenRouterReasoningEffort(OpenRouterReasoningEffort.HIGH)
        store(Bailian.profile())
        val cfg = p.aiCallConfig()
        assertEquals(60, cfg.aiReadTimeoutSeconds)
        assertEquals(OpenRouterReasoningEffort.DISABLED, cfg.reasoningEffort)
        // The compatibility field survives in config; CUSTOM_OPENAI never serializes a Gemini tool.
        assertTrue(cfg.geminiGoogleSearch)
        assertEquals(AIProvider.CUSTOM_OPENAI, cfg.provider)
    }

    @Test fun emptyStore_usesBailianFactoryDefaultsBeforeMigration() = runBlocking {
        val cfg = prefs().aiCallConfig()
        assertEquals(Bailian.profile(), cfg.profile)
        assertEquals(DEFAULT_AI_READ_TIMEOUT_SECONDS, cfg.aiReadTimeoutSeconds)
        assertEquals(DEFAULT_MAX_RESPONSE_TOKENS, cfg.maxResponseTokens)
        assertEquals(OpenRouterReasoningEffort.DISABLED, cfg.reasoningEffort)
        assertFalse(cfg.geminiGoogleSearch)
        assertFalse(cfg.fallbackEnabled)
        assertNull(cfg.fallbackProfile)
    }

    @Test fun everyLegacyReasoningSetting_keepsFlatCap() = runBlocking {
        for (effort in OpenRouterReasoningEffort.entries) {
            prefs().setOpenRouterReasoningEffort(effort)
            store(Bailian.profile().copy(reasoningEffort = effort.storageKey))
            val cfg = prefs().aiCallConfig()
            assertEquals(DEFAULT_MAX_RESPONSE_TOKENS, cfg.maxResponseTokens)
            assertEquals(OpenRouterReasoningEffort.DISABLED, cfg.reasoningEffort)
        }
    }

    @Test fun profileTimeout_clampsAtBothBounds() = runBlocking {
        for ((value, expected) in listOf(5 to MIN_AI_READ_TIMEOUT_SECONDS, 9999 to MAX_AI_READ_TIMEOUT_SECONDS)) {
            store(Bailian.profile().copy(readTimeoutSeconds = value))
            assertEquals(expected, prefs().aiCallConfig().aiReadTimeoutSeconds)
        }
    }

    @Test fun explicitOverrideAndStaleFallback_cannotChangeEndpointModelOrCredentialSlot() = runBlocking {
        val fixed = Bailian.profile().copy(model = "qwen4-max", readTimeoutSeconds = 90)
        store(fixed)
        val foreign = fixed.copy(id = UUID.randomUUID(), provider = AIProvider.OPENROUTER,
            baseUrl = "https://other.example/v1", model = "external-model", readTimeoutSeconds = 800)
        prefs().mutateProfiles { it += foreign }
        prefs().setActiveAiProfileId(foreign.id.toString())
        prefs().setFallbackEnabled(true)
        prefs().setFallbackAiProfileId(foreign.id.toString())
        val cfg = prefs().aiCallConfig(foreign)
        assertEquals(fixed, cfg.profile)
        assertEquals(Bailian.BASE_URL, cfg.customBaseUrl)
        assertEquals(90, cfg.aiReadTimeoutSeconds)
        assertFalse(cfg.fallbackEnabled)
        assertNull(cfg.fallbackProfile)
    }
}

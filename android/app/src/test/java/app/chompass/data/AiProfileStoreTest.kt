package app.chompass.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import app.chompass.models.AiProfile
import app.chompass.models.AIProvider
import app.chompass.models.Bailian
import app.chompass.models.SpeechProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.UUID

/** Legacy storage stays decodable; effective configuration is always the fixed Beijing channel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class AiProfileStoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private fun keychain() = context.getSharedPreferences("keychain-test", Context.MODE_PRIVATE)
    private fun keyStore() = KeyStore(context, keychain())
    private fun prefs() = PreferencesStore(context)
    private fun profile(name: String, provider: AIProvider = AIProvider.GEMINI, model: String? = null) = AiProfile(
        id = UUID.randomUUID(), name = name, provider = provider, model = model,
        createdAt = Instant.ofEpochMilli(1_700_000_000_000),
    )

    @Before fun resetStores() {
        runBlocking { prefs().dataStore.edit { it.clear() } }
        keychain().edit().clear().commit()
    }

    private suspend fun rawProfiles(): List<AiProfile> =
        prefs().decodeAiProfiles(prefs().dataStore.data.first()[Keys.AI_PROFILES_JSON])

    @Test fun legacyProfiles_roundTripWithoutBecomingEffective() = runBlocking {
        val a = profile("Gemini", model = "gemini-3.8-flash")
        val b = profile("Local", AIProvider.CUSTOM_OPENAI, "local-model").copy(baseUrl = "http://localhost:1234/v1")
        prefs().mutateProfiles { it += a; it += b }
        prefs().setActiveAiProfileId(b.id.toString())
        assertEquals(listOf(a, b), rawProfiles())
        assertEquals(listOf(Bailian.profile()), prefs().aiProfiles.first())
        assertEquals(Bailian.profile(), prefs().activeAiProfile.first())
    }

    @Test fun activeProfile_ignoresMissingOrStaleLegacySelection() = runBlocking {
        prefs().mutateProfiles { it += profile("First"); it += Bailian.profile().copy(model = "qwen4-max") }
        assertNull(prefs().activeAiProfileId.first())
        assertEquals("qwen4-max", prefs().activeAiProfile.first()?.model)
        prefs().setActiveAiProfileId(UUID.randomUUID().toString())
        assertEquals(Bailian.PROFILE_ID, prefs().activeAiProfile.first()?.id)
    }

    @Test fun malformedProfilesJson_usesSafeDefaultAndCanRecover() = runBlocking {
        prefs().dataStore.edit { it[Keys.AI_PROFILES_JSON] = "{not json" }
        assertTrue(rawProfiles().isEmpty())
        assertEquals(Bailian.profile(), prefs().activeAiProfile.first())
        prefs().editActiveProfile { it.copy(model = "qwen3-vl-plus") }
        assertEquals("qwen3-vl-plus", rawProfiles().single().model)
    }

    @Test fun migration_discardsLegacyChannelsWithoutReinterpretingTheirKeys() = runBlocking {
        val p = prefs(); val ks = keyStore()
        p.dataStore.edit {
            it[Keys.SELECTED_AI_PROVIDER] = "GEMINI"
            it[Keys.SELECTED_AI_MODEL] = "gemini-3.8-flash"
            it[Keys.customBaseUrl(AIProvider.CUSTOM_OPENAI)] = "http://192.168.1.10:1234/v1"
            it[Keys.FALLBACK_PROVIDER] = "OPENAI"
            it[Keys.FALLBACK_MODEL] = "gpt-4o-mini"
            it[Keys.FALLBACK_ENABLED] = true
        }
        ks.setApiKey(AIProvider.GEMINI, "gemini-key")
        ks.setApiKey(AIProvider.CUSTOM_OPENAI, "local-key")
        ks.setFallbackApiKey(AIProvider.OPENAI, "fallback-key")
        p.ensureAiProfilesMigrated(ks, context)
        assertEquals(listOf(Bailian.profile()), rawProfiles())
        assertEquals(Bailian.PROFILE_ID.toString(), p.activeAiProfileId.first())
        assertFalse(p.fallbackEnabled.first())
        assertNull(p.fallbackAiProfile.first())
        assertNull(p.fallbackAiProfileId.first())
        assertNull(ks.profileApiKey(Bailian.PROFILE_ID))
        assertNull(ks.apiKey(AIProvider.GEMINI))
        assertNull(ks.apiKey(AIProvider.CUSTOM_OPENAI))
        assertNull(ks.fallbackApiKey(AIProvider.OPENAI))
        val stored = p.dataStore.data.first()
        listOf(Keys.SELECTED_AI_PROVIDER, Keys.SELECTED_AI_MODEL, Keys.FALLBACK_PROVIDER, Keys.FALLBACK_MODEL,
            Keys.customBaseUrl(AIProvider.CUSTOM_OPENAI)).forEach { assertNull(stored[it]) }
    }

    @Test fun migration_freshInstallCreatesSingleFixedBailianProfile() = runBlocking {
        prefs().ensureAiProfilesMigrated(keyStore(), context)
        assertEquals(listOf(Bailian.profile()), rawProfiles())
        assertEquals(Bailian.BASE_URL, prefs().activeAiProfile.first()?.baseUrl)
        assertNull(keyStore().profileApiKey(Bailian.PROFILE_ID))
    }

    @Test fun migration_legacyOnDeviceSelectionCannotRestoreKeylessChannel() = runBlocking {
        prefs().dataStore.edit { it[Keys.SELECTED_AI_PROVIDER] = "ON_DEVICE" }
        prefs().ensureAiProfilesMigrated(keyStore(), context)
        assertEquals(Bailian.profile(), rawProfiles().single())
        assertFalse(prefs().fallbackEnabled.first())
    }

    @Test fun migration_onlyExactBeijingEndpointCanDonateCredential() = runBlocking {
        val ks = keyStore()
        val foreign = profile("Not Beijing", AIProvider.CUSTOM_OPENAI).copy(baseUrl = "https://dashscope-intl.aliyuncs.com/compatible-mode/v1")
        val beijing = profile("Beijing", AIProvider.CUSTOM_OPENAI, "qwen4-max").copy(baseUrl = Bailian.BASE_URL + "/")
        prefs().mutateProfiles { it += foreign; it += beijing }
        ks.setProfileApiKey(foreign.id, "foreign-key")
        ks.setProfileApiKey(beijing.id, "beijing-key")
        prefs().ensureAiProfilesMigrated(ks, context)
        assertEquals(Bailian.profile(beijing), rawProfiles().single())
        assertEquals("beijing-key", ks.profileApiKey(Bailian.PROFILE_ID))
        assertNull(ks.profileApiKey(foreign.id))
        assertNull(ks.profileApiKey(beijing.id))
    }

    @Test fun migration_existingFixedKeyAndModelSurviveRepeatStartup() = runBlocking {
        val ks = keyStore()
        val fixed = Bailian.profile().copy(model = "qwen3-vl-plus")
        val old = profile("Old Beijing", AIProvider.CUSTOM_OPENAI).copy(baseUrl = Bailian.BASE_URL)
        prefs().mutateProfiles { it += old; it += fixed }
        ks.setProfileApiKey(old.id, "stale-key")
        ks.setProfileApiKey(fixed.id, "current-key")
        repeat(2) {
            ks.setApiKey(AIProvider.GEMINI, "legacy-key")
            prefs().ensureAiProfilesMigrated(ks, context)
            assertEquals(listOf(fixed), rawProfiles())
            assertEquals("current-key", ks.profileApiKey(fixed.id))
            assertNull(ks.profileApiKey(old.id))
            assertNull(ks.apiKey(AIProvider.GEMINI))
        }
    }

    @Test fun clearLegacyAiKeys_preservesProfileSpeechAndWebDavEntries() {
        val ks = keyStore(); val id = UUID.randomUUID()
        ks.setApiKey(AIProvider.GEMINI, "legacy-primary")
        ks.setFallbackApiKey(AIProvider.OPENAI, "legacy-fallback")
        ks.setProfileApiKey(id, "profile-key")
        ks.setSpeechApiKey(SpeechProvider.OPENAI, "speech")
        ks.setWebDavPassword("webdav")
        ks.clearLegacyAiKeys()
        assertNull(ks.apiKey(AIProvider.GEMINI))
        assertNull(ks.fallbackApiKey(AIProvider.OPENAI))
        assertEquals("profile-key", ks.profileApiKey(id))
        assertEquals("speech", ks.speechApiKey(SpeechProvider.OPENAI))
        assertEquals("webdav", ks.webDavPassword())
    }

    @Test fun setProfileApiKey_blankDeletesEntry() {
        val ks = keyStore(); val id = UUID.randomUUID()
        ks.setProfileApiKey(id, "secret")
        assertEquals("secret", ks.profileApiKey(id))
        ks.setProfileApiKey(id, "  ")
        assertNull(ks.profileApiKey(id))
    }

    @Test fun addAndActivateLegacyProfile_cannotReplaceEffectiveBailian() = runBlocking {
        val fixed = Bailian.profile().copy(model = "qwen4-max")
        val added = profile("Local", AIProvider.CUSTOM_OPENAI).copy(baseUrl = "http://localhost:1234/v1")
        prefs().mutateProfiles { it += fixed }
        prefs().addAndActivateProfile(added)
        assertEquals(listOf(fixed, added), rawProfiles())
        assertEquals(added.id.toString(), prefs().activeAiProfileId.first())
        assertEquals(fixed, prefs().activeAiProfile.first())
    }

    @Test fun rawProfiles_preserveAdvancedFieldsWhileRuntimeNormalizesChannel() = runBlocking {
        val tuned = Bailian.profile().copy(readTimeoutSeconds = 90, reasoningEffort = "high",
            geminiGoogleSearch = true, baseUrl = "https://untrusted.example/v1", visionModel = "old-vision")
        prefs().mutateProfiles { it += tuned }
        assertEquals(tuned, rawProfiles().single())
        val effective = prefs().activeAiProfile.first()!!
        assertEquals(90, effective.readTimeoutSeconds)
        assertEquals("disabled", effective.reasoningEffort)
        assertEquals(Bailian.BASE_URL, effective.baseUrl)
        assertNull(effective.geminiGoogleSearch)
        assertNull(effective.visionModel)
    }

    @Test fun legacyJson_ignoresRemovedTokenField() = runBlocking {
        prefs().dataStore.edit { it[Keys.AI_PROFILES_JSON] = """
            [{"id":"11111111-1111-1111-1111-111111111111","name":"Legacy","provider":"OpenRouter","model":"x","createdAt":1700000000000,"maxResponseTokens":8192}]
        """.trimIndent() }
        assertEquals(AIProvider.OPENROUTER, rawProfiles().single().provider)
        assertEquals(Bailian.profile(), prefs().activeAiProfile.first())
    }

    @Test fun legacyJson_missingAdvancedFieldsDecodesWithNulls() = runBlocking {
        prefs().dataStore.edit { it[Keys.AI_PROFILES_JSON] = """
            [{"id":"11111111-1111-1111-1111-111111111111","name":"Legacy","provider":"OpenRouter","model":"x","createdAt":1700000000000}]
        """.trimIndent() }
        val decoded = rawProfiles().single()
        assertEquals(AIProvider.OPENROUTER, decoded.provider)
        assertNull(decoded.readTimeoutSeconds)
        assertNull(decoded.reasoningEffort)
        assertNull(decoded.geminiGoogleSearch)
        assertNull(decoded.analysisModel)
    }

    @Test fun legacyProviderSwitch_cannotChangeChannelAndInvalidatesPreviousKey() = runBlocking {
        val ks = keyStore()
        prefs().editActiveProfile { it.copy(model = "qwen4-max") }
        ks.setProfileApiKey(Bailian.PROFILE_ID, "bailian-key")
        assertTrue(prefs().switchActiveProfileProvider(ks, AIProvider.OPENAI, AIProvider.OPENAI.defaultModel))
        assertEquals(Bailian.profile(), prefs().activeAiProfile.first())
        assertNull(ks.profileApiKey(Bailian.PROFILE_ID))
    }

    @Test fun sameProviderSwitch_preservesFixedKeyAndModel() = runBlocking {
        val ks = keyStore()
        prefs().editActiveProfile { it.copy(model = "qwen4-max") }
        ks.setProfileApiKey(Bailian.PROFILE_ID, "bailian-key")
        assertFalse(prefs().switchActiveProfileProvider(ks, AIProvider.CUSTOM_OPENAI, Bailian.DEFAULT_MODEL))
        assertEquals("qwen4-max", prefs().activeAiProfile.first()?.model)
        assertEquals("bailian-key", ks.profileApiKey(Bailian.PROFILE_ID))
    }

    @Test fun retainProfileKeys_dropsOrphansAndKeepsExplicitLiveIds() {
        val ks = keyStore(); val live = UUID.randomUUID(); val gone = UUID.randomUUID()
        ks.setProfileApiKey(live, "live-key"); ks.setProfileApiKey(gone, "gone-key")
        ks.setSpeechApiKey(SpeechProvider.OPENAI, "speech")
        keychain().edit().putString("apikey_profile_not-a-uuid", "bad").commit()
        ks.retainProfileKeys(setOf(live))
        assertNull(ks.profileApiKey(gone))
        assertEquals("live-key", ks.profileApiKey(live))
        assertEquals("speech", ks.speechApiKey(SpeechProvider.OPENAI))
        assertNull(keychain().getString("apikey_profile_not-a-uuid", null))
    }

    @Test fun corruptProfileIdsDecoder_doesNotAuthorizeOrphanSweep() {
        val ks = keyStore(); val id = UUID.randomUUID()
        ks.setProfileApiKey(id, "keep-me")
        val ids = decodeAiProfileIdsOrNull(prefs().json, "{")
        assertNull(ids)
        ids?.let(ks::retainProfileKeys)
        assertEquals("keep-me", ks.profileApiKey(id))
    }

    @Test fun corruptProfiles_startupPreservesRawDataAndAllCredentialSlots() = runBlocking {
        val p = prefs(); val ks = keyStore(); val id = UUID.randomUUID()
        ks.setProfileApiKey(id, "recoverable-profile")
        ks.setProfileApiKey(Bailian.PROFILE_ID, "current-bailian")
        ks.setApiKey(AIProvider.GEMINI, "legacy-key")
        ks.setFallbackApiKey(AIProvider.OPENAI, "legacy-fallback")
        ks.setSpeechApiKey(SpeechProvider.OPENAI, "speech-key")
        ks.setWebDavPassword("sync-password")
        p.dataStore.edit {
            it[Keys.AI_PROFILES_JSON] = "{broken"
            it[Keys.ACTIVE_AI_PROFILE_ID] = id.toString()
            it[Keys.FALLBACK_ENABLED] = true
        }
        val beforePrefs = p.dataStore.data.first()
        val beforeKeys = keychain().all.toMap()
        repeat(2) { p.ensureAiProfilesMigrated(ks, context) }
        assertEquals(beforePrefs, p.dataStore.data.first())
        assertEquals(beforeKeys, keychain().all)
        // Preserving damaged storage does not re-enable legacy network routes.
        assertEquals(Bailian.profile(), p.activeAiProfile.first())
        assertFalse(p.fallbackEnabled.first())
    }

    @Test fun unsupportedProfileSchema_startupDoesNotEraseRecoverableCredentials() = runBlocking {
        val p = prefs(); val ks = keyStore(); val id = UUID.randomUUID()
        val raw = """[{"id":"$id","name":"Newer version","provider":"FutureProvider","createdAt":1700000000000}]"""
        p.dataStore.edit { it[Keys.AI_PROFILES_JSON] = raw }
        ks.setProfileApiKey(id, "future-key")
        p.ensureAiProfilesMigrated(ks, context)
        assertEquals(raw, p.dataStore.data.first()[Keys.AI_PROFILES_JSON])
        assertEquals("future-key", ks.profileApiKey(id))
    }
}

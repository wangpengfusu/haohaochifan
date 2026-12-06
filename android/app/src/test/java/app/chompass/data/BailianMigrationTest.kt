package app.chompass.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import app.chompass.models.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class BailianMigrationTest {
    @Test fun oldCredentialsNeverBecomeBailianCredentials() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PreferencesStore(context)
        prefs.dataStore.edit { it.clear() }
        val storage = context.getSharedPreferences("bailian-test", Context.MODE_PRIVATE)
        storage.edit().clear().commit()
        val keys = KeyStore(context, storage)
        val old = AiProfile(UUID.randomUUID(), "old", AIProvider.GEMINI, createdAt = Instant.EPOCH)
        prefs.mutateProfiles { it += old }
        keys.setProfileApiKey(old.id, "old-provider-secret")
        prefs.setFallbackEnabled(true)
        // Even before the asynchronous migration finishes, the reader is safe.
        assertEquals(Bailian.PROFILE_ID, prefs.activeAiProfile.first()!!.id)
        prefs.ensureAiProfilesMigrated(keys, context)
        assertNull(keys.profileApiKey(Bailian.PROFILE_ID))
        assertEquals(1, prefs.aiProfiles.first().size)
        val cfg = prefs.aiCallConfig(old)
        assertEquals(Bailian.BASE_URL, cfg.customBaseUrl)
        assertEquals(Bailian.DEFAULT_MODEL, cfg.selectedModel)
        assertFalse(cfg.fallbackEnabled)
        assertNull(cfg.fallbackProfile)
        keys.setProfileApiKey(Bailian.PROFILE_ID, "new-bailian-secret")
        prefs.editActiveProfile { it.copy(model = "qwen4-max", baseUrl = "https://old.example/v1") }
        prefs.ensureAiProfilesMigrated(keys, context)
        assertEquals("new-bailian-secret", keys.profileApiKey(Bailian.PROFILE_ID))
        assertEquals("qwen4-max", prefs.aiCallConfig().selectedModel)
        assertEquals(Bailian.BASE_URL, prefs.aiCallConfig().customBaseUrl)
    }
    @Test fun existingBeijingKeyMigratesOnce() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PreferencesStore(context)
        prefs.dataStore.edit { it.clear() }
        val storage = context.getSharedPreferences("bailian-test", Context.MODE_PRIVATE)
        storage.edit().clear().commit()
        val keys = KeyStore(context, storage)
        val old = AiProfile(UUID.randomUUID(), "Beijing", AIProvider.CUSTOM_OPENAI,
            model = "qwen4-max", baseUrl = Bailian.BASE_URL, createdAt = Instant.EPOCH)
        prefs.mutateProfiles { it += old }
        keys.setProfileApiKey(old.id, "bailian-secret")
        prefs.ensureAiProfilesMigrated(keys, context)
        prefs.ensureAiProfilesMigrated(keys, context)
        assertEquals("bailian-secret", keys.profileApiKey(Bailian.PROFILE_ID))
        assertEquals("qwen4-max", prefs.aiCallConfig().selectedModel)
    }
}

package app.chompass.data

import android.app.Application
import app.chompass.models.CoachGuide
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class CoachGuideTest {
    @Test fun secondLaunchAfterGreetingNeedsNoProfile() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val first = PreferencesStore(app)
        first.dataStore.edit { it.clear() }
        first.setOnboardingCompleted(true)
        val nextLaunch = PreferencesStore(app)
        assertTrue(withTimeout(3000) { nextLaunch.readColdStartPrefs().onboarded })
        assertNull(nextLaunch.userProfile.first())
    }

    @Test fun optionalFieldsAndSkippingPersistAcrossLaunches() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val prefs = PreferencesStore(app)
        prefs.dataStore.edit { it.clear() }
        val fresh = prefs.coachGuide.first()
        assertTrue(runCatching { fresh.withDetails("", "", "") }.isFailure)
        assertTrue(runCatching { fresh.withDetails("", "NaN", "20") }.isFailure)
        val partial = fresh.withDetails("", "63.5", "")
        prefs.saveCoachGuide(partial)
        assertEquals(partial, PreferencesStore(app).coachGuide.first())
        assertNull(prefs.userProfile.first())
        assertEquals("体重 63.5 kg", partial.facts())
        prefs.saveCoachGuide(fresh.copy(stage = CoachGuide.Stage.DONE))
        assertTrue(PreferencesStore(app).coachGuide.first().facts().isEmpty())
    }
}

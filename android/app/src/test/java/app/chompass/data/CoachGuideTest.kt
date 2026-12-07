package app.chompass.data

import android.app.Application
import app.chompass.models.CoachGuide
import app.chompass.models.FitnessPlan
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

    @Test fun starterPlanIsEditableAndGreetingDoesNotOverwriteIt() = runBlocking {
        val prefs = PreferencesStore(RuntimeEnvironment.getApplication())
        prefs.dataStore.edit { it.clear() }
        val starter = FitnessPlan(listOf(1, 3, 5), 20, title = "Starter", instructions = "Easy walk")

        prefs.completeWelcome(starter)
        assertTrue(prefs.hasCompletedOnboarding.first())
        assertEquals(starter, prefs.fitnessPlan.first())

        prefs.setFitnessCompleted("2026-12-07", true)
        prefs.updateFitnessPlan(starter, listOf(4, 2), 30, " My plan ", " Chair exercises ")
        prefs.completeWelcome(starter)
        val edited = starter.copy(trainingDays = listOf(2, 4), sessionMinutes = 30,
            title = "My plan", instructions = "Chair exercises")
        assertEquals(edited, prefs.fitnessPlan.first())
        assertEquals(setOf("2026-12-07"), prefs.fitnessCompletedDates.first())
        assertTrue(runCatching {
            prefs.updateFitnessPlan(edited, listOf(2, 4), 30, "  ", "Still has instructions")
        }.isFailure)
        assertTrue(runCatching {
            prefs.updateFitnessPlan(edited, listOf(2, 4), 30, "Still has a title", "\t \n")
        }.isFailure)
        assertTrue(runCatching { prefs.updateFitnessPlan(starter, listOf(1), 10, "", "") }.isFailure)
        assertEquals(edited, prefs.fitnessPlan.first())
    }

    @Test fun greetingPreservesAPlanThatAlreadyExists() = runBlocking {
        val prefs = PreferencesStore(RuntimeEnvironment.getApplication())
        prefs.dataStore.edit { it.clear() }
        val existing = FitnessPlan(listOf(7), 35, paused = true, title = "Existing")
        prefs.setFitnessPlan(existing)

        prefs.completeWelcome(FitnessPlan(listOf(1, 3, 5), 20))

        assertEquals(existing, prefs.fitnessPlan.first())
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

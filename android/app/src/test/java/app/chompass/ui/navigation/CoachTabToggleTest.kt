package app.chompass.ui.navigation

import android.app.Application
import app.chompass.data.PreferencesStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The new primary navigation keeps the character conversation available
 * regardless of whether AI features are configured or enabled.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class CoachTabToggleTest {
    @Test
    fun bottomTabs_keepsThreePrimaryDestinationsVisible() {
        assertEquals(3, bottomTabs(true).size)
        assertTrue(bottomTabs(true).any { it.route == ChompassRoutes.COACH })
        assertTrue(bottomTabs(false).any { it.route == ChompassRoutes.COACH })
        assertTrue(bottomTabs().any { it.route == ChompassRoutes.HOME })
        assertTrue(bottomTabs().any { it.route == ChompassRoutes.FITNESS_PLAN })
        assertFalse(bottomTabs().any { it.route == ChompassRoutes.PROGRESS })
    }

    @Test
    fun coachTabEnabled_defaultsTrue_andPersists() = runBlocking {
        val prefs = PreferencesStore(RuntimeEnvironment.getApplication())
        assertTrue(prefs.coachTabEnabled.first())

        prefs.setCoachTabEnabled(false)
        assertFalse(prefs.coachTabEnabled.first())

        prefs.setCoachTabEnabled(true)
        assertTrue(prefs.coachTabEnabled.first())
    }

    // Codeberg #20 phase 2: the master AI-features switch defaults ON and hides
    // the coach tab as well (combined with coachTabEnabled in NoFUDNavHost).
    // The DataStore is a process-wide singleton, so reset to the default first
    // (the pristine-default assertion lives in AiFeaturesGateTest).
    @Test
    fun aiFeaturesEnabled_persistsWithoutHidingZhouzhouTab() = runBlocking {
        val prefs = PreferencesStore(RuntimeEnvironment.getApplication())
        prefs.setAiFeaturesEnabled(true)
        assertTrue(prefs.aiFeaturesEnabled.first())

        prefs.setAiFeaturesEnabled(false)
        assertFalse(prefs.aiFeaturesEnabled.first())

        prefs.setAiFeaturesEnabled(true)
        assertTrue(prefs.aiFeaturesEnabled.first())

        assertTrue(bottomTabs(showCoachTab = false).any { it.route == ChompassRoutes.COACH })
    }
}

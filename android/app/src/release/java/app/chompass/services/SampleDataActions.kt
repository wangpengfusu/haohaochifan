package app.chompass.services

import app.chompass.AppContainer
import app.chompass.DebugIntentActions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Release keeps the UI's idle signal without linking debug fixtures. */
@Suppress("UNUSED_PARAMETER")
internal class SampleDataActions(container: AppContainer) {
    val seeding: StateFlow<Boolean> = MutableStateFlow(false)
    suspend fun run(actions: DebugIntentActions) = Unit
}

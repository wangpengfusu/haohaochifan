package app.chompass.ui.coach

import kotlinx.coroutines.flow.MutableStateFlow

object CoachRequests {
    val pending = MutableStateFlow<String?>(null)
    fun open(prompt: String, navigate: () -> Unit) { pending.value = prompt; navigate() }
}

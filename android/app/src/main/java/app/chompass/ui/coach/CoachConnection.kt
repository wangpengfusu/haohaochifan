package app.chompass.ui.coach

import app.chompass.AppContainer
import app.chompass.models.AIProvider
import app.chompass.models.Bailian
import app.chompass.services.ai.FoodAnalysisService
import app.chompass.services.ai.OpenAICompatibleClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

internal val bailianKey = Regex("sk-[a-zA-Z0-9_-]{12,}", RegexOption.IGNORE_CASE)

internal suspend fun connectCoachKey(container: AppContainer, key: String) {
    require(bailianKey.matches(key))
    val model = Bailian.model(container.prefs.aiCallConfig().selectedModel)
    withContext(Dispatchers.IO) {
        val client = FoodAnalysisService.defaultClient.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()
        val reply = OpenAICompatibleClient.chat(client, Bailian.BASE_URL, model, key,
            "Reply OK.", emptyList(), "Connection test. Reply OK.", AIProvider.CUSTOM_OPENAI, 32)
        check(reply.isNotBlank())
        check(container.keyStore.setProfileApiKeyConfirmed(Bailian.PROFILE_ID, key))
    }
    container.prefs.setAiFeaturesEnabled(true)
}

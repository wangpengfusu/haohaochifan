package app.chompass.models

import java.time.Instant
import java.util.UUID

/** Single cloud channel. Historical provider enum values remain readable for migration only. */
object Bailian {
    const val BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
    const val DEFAULT_MODEL = "qwen3.7-plus"
    val MODELS = listOf(DEFAULT_MODEL, "qwen4-max", "qwen3-vl-plus")
    val PROFILE_ID: UUID = UUID.fromString("b411a100-0000-4000-8000-000000000001")
    fun model(value: String?): String = value?.takeIf { it in MODELS } ?: DEFAULT_MODEL
    fun profile(source: AiProfile? = null): AiProfile = AiProfile(
        id = PROFILE_ID, name = "阿里云百炼", provider = AIProvider.CUSTOM_OPENAI,
        model = model(source?.model), baseUrl = BASE_URL,
        createdAt = source?.createdAt ?: Instant.EPOCH,
        readTimeoutSeconds = source?.readTimeoutSeconds,
        reasoningEffort = "disabled",
    )
    fun isBeijingProfile(profile: AiProfile): Boolean =
        profile.provider == AIProvider.CUSTOM_OPENAI && profile.baseUrl?.trimEnd('/') == BASE_URL
}

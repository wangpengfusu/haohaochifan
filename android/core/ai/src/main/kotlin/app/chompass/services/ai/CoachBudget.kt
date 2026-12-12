package app.chompass.services.ai

import app.chompass.models.ChatMessage

const val COACH_TOKEN_LIMIT = 32768
const val TOOL_RESULT_LIMIT = 16000

// UTF-8 byte length is deliberately conservative for mixed CJK and Latin text.
fun estimateText(value: String) = value.toByteArray().size

fun recentExchanges(history: List<ChatMessage>, limit: Int): List<ChatMessage> {
    var remaining = limit
    var first = history.size
    while (first >= 2) {
        val question = history[first - 2]
        val answer = history[first - 1]
        if (question.role != ChatMessage.Role.USER || answer.role != ChatMessage.Role.ASSISTANT) break
        remaining -= estimateText(question.content) + estimateText(answer.content) + 96
        if (remaining < 0) break
        first -= 2
    }
    return history.drop(first)
}

fun historyBudget(tools: Int, system: String, query: String, output: Int): Int {
    val available = COACH_TOKEN_LIMIT - tools - estimateText(system) - estimateText(query) - output - 4096
    return available.coerceIn(0, 8192)
}

data class CoachBudget(
    val textTokens: Long,
    val imageEstimate: Int,
    val estimationMethod: String = "utf8-upper-v1",
)

fun coachBudget(messages: String, imageBytes: Int?, tools: Int, output: Int): CoachBudget {
    val imageEstimate = if (imageBytes == null) 0 else 2048
    val encoded = imageBytes?.toLong()?.times(4)?.div(3) ?: 0L
    val text = (estimateText(messages) - encoded).coerceAtLeast(0)
    check(text + tools + output + imageEstimate <= COACH_TOKEN_LIMIT) { "Coach context exceeds budget" }
    return CoachBudget(text, imageEstimate)
}

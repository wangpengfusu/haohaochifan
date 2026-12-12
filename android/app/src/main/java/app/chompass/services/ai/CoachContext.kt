package app.chompass.services.ai

import app.chompass.data.ContextManifest
import app.chompass.data.PlanBaseline
import app.chompass.data.PreferencesStore
import app.chompass.data.planHistory
import app.chompass.data.chatDigest
import app.chompass.data.recordManifest
import app.chompass.models.ChatMessage
import app.chompass.models.DailyEvidence
import app.chompass.models.FoodEntry
import app.chompass.models.evidenceWindow
import app.chompass.models.summarizeEvidence
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

internal const val COACH_TOKEN_LIMIT = 32768
internal const val TOOL_RESULT_LIMIT = 16000

// UTF-8 byte length is deliberately conservative for mixed CJK and Latin text.
internal fun estimateText(value: String) = value.toByteArray().size

internal fun recentExchanges(history: List<ChatMessage>, limit: Int): List<ChatMessage> {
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

class CoachContext internal constructor(
    val baseline: PlanBaseline,
    val turnId: String,
    val task: String,
    val prompt: String,
    val sources: List<String>,
) {
    suspend fun record(
        prefs: PreferencesStore, round: Int, attempt: Int, messages: JSONArray,
        tools: Int, output: Int, image: ByteArray?, history: List<ChatMessage>, kept: List<ChatMessage>,
    ) {
        val deps = requireNotNull(baseline.dependencies)
        val imageEstimate = if (image == null) 0 else 2048
        val textTokens = estimateText(messages.toString()) - (image?.size?.toLong()?.times(4)?.div(3) ?: 0L)
        check(textTokens + tools + output + imageEstimate <= COACH_TOKEN_LIMIT) { "Coach context exceeds budget" }
        val requestId = UUID.randomUUID().toString()
        val now = Instant.now()
        val toolRefs = (0 until messages.length()).mapNotNull { index ->
            val message = messages.optJSONObject(index)
            if (message?.optString("role") == "tool") "tool:" + message.optString("tool_call_id") else null
        }
        val manifest = JSONObject().apply {
            put("requestId", requestId)
            put("turnId", turnId)
            put("taskId", task)
            put("round", round)
            put("attempt", attempt)
            put("zone", deps.zone)
            put("generatedAt", now.toString())
            put("sourceRefs", JSONArray(sources + toolRefs + kept.map { "chat:${it.id}" } + "chat:$turnId"))
            put("dependencyRefs", JSONObject().put("epoch", deps.epoch).put("day", deps.day)
                .put("plan", baseline.planRevision).put("profile", baseline.profileRevision)
                .put("diary", deps.diaryToken).put("untracked", deps.untrackedHash)
                .put("memory", deps.memoryKey.toByteArray().chatDigest())
                .put("checkins", deps.checkinsHash).put("guide", deps.guideHash))
            put("omissions", JSONArray(history.dropLast(kept.size).map {
                JSONObject().put("sourceRef", "chat:${it.id}").put("reason", "history_window")
            }))
            put("budget", JSONObject().put("textTokens", textTokens).put("toolsTokens", tools)
                .put("imageEstimate", imageEstimate).put("outputReserved", output).put("estimationMethod", "utf8-upper-v1"))
        }
        prefs.recordManifest(ContextManifest(requestId, turnId, now.toEpochMilli(), manifest.toString()), baseline)
    }
}

internal suspend fun PreferencesStore.coachContext(
    query: String, turnId: String, meals: List<FoodEntry>, baseline: PlanBaseline, memoryIds: List<String>,
): CoachContext {
    val dependencies = requireNotNull(baseline.dependencies)
    val zone = ZoneId.of(dependencies.zone)
    val window = evidenceWindow(query, LocalDate.parse(dependencies.day))
    val history = planHistory.first()
    val marks = chatStore.database.evidence().coverageBetween(window.fromDate, window.toDateExclusive)
        .associateBy { it.date }
    val untracked = untrackedDays.first()
    val byDay = meals.filterNot { it.planned }.groupBy { it.timestamp.atZone(zone).toLocalDate() }
    val sources = memoryIds.mapTo(mutableListOf()) { "memory:$it" }
    val end = LocalDate.parse(window.toDateExclusive)
    val days = generateSequence(LocalDate.parse(window.fromDate)) { it.plusDays(1) }.takeWhile { it < end }.map { day ->
        val date = day.toString()
        val logged = byDay[day]
        val done = history.completed[date]
        val legacy = done?.evidenceType == "legacy_date_checkin"
        val schedule = history.training(day)
        val mark = marks[date]
        val status = when {
            date in untracked -> "partial"
            mark?.status == "fasted" && logged != null -> "unknown"
            mark?.status == "complete" && logged == null -> "unknown"
            else -> mark?.status ?: "unknown"
        }
        sources.add("diary:$date:${dependencies.epoch}")
        if (done != null) sources.add("checkin:${done.id}")
        schedule.current?.let { sources.add("session:${it.id}") }
        DailyEvidence(date, logged?.sumOf { it.calories }, status,
            schedule.scheduled, done != null, legacy, schedule.current?.id)
    }.toList()
    val evidence = Json.encodeToString(summarizeEvidence(window, days))
    val prompt = "Task evidence DATA ($zone). Report logged and confirmed-complete denominators separately. " +
        "Missing is unknown. Count only known scheduled sessions. $evidence"
    return CoachContext(baseline, turnId, window.taskType, prompt, sources)
}

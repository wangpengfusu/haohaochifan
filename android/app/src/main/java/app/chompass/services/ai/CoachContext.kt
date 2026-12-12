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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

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
        val budget = coachBudget(messages.toString(), image?.size, tools, output)
        val requestId = UUID.randomUUID().toString()
        val now = Instant.now()
        val toolRefs = (0 until messages.length()).mapNotNull { index ->
            val message = messages.optJSONObject(index)
            if (message?.optString("role") == "tool") "tool:" + message.optString("tool_call_id") else null
        }
        val manifest = JSONObject().apply {
            put("schemaVersion", 1)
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
            put("budget", JSONObject().put("textTokens", budget.textTokens).put("toolsTokens", tools)
                .put("imageEstimate", budget.imageEstimate).put("outputReserved", output).put("estimationMethod", budget.estimationMethod))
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
    val notes = chatStore.database.meals().noteDates(window.fromDate, window.toDateExclusive).toSet()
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
            date in notes || date in untracked -> "partial"
            mark?.status == "fasted" && logged != null -> "unknown"
            mark?.status == "complete" && logged == null -> "unknown"
            else -> mark?.status ?: "unknown"
        }
        sources.add("diary:$date:${dependencies.epoch}")
        if (done != null) sources.add("checkin:${done.id}")
        schedule.current?.let { sources.add("session:${it.id}") }
        val report = history.feedback[date]?.takeIf { it.id == schedule.current?.id }
        val due = date < dependencies.day || done != null || !report?.outcome.isNullOrEmpty()
        val scheduled = schedule.scheduled?.let { it && due && schedule.prescription?.version?.source != "welcome" }
        DailyEvidence(date, logged?.sumOf { it.calories }, status,
            scheduled, done != null, legacy, schedule.current?.id, date in notes, report?.outcome)
    }.toList()
    val prompt = evidencePrompt(window, days, zone)
    return CoachContext(baseline, turnId, window.taskType, prompt, sources)
}

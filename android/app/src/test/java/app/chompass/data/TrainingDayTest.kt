package app.chompass.data

import app.chompass.models.FitnessPlan
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TrainingDayTest {
    @Test fun sharedPrescriptionsReplacementsAndPause() {
        val fixture = Json.parseToJsonElement(
            File("../../testdata/parity/coach_memory/training-day.json").readText()
        ).jsonObject
        val versions = fixture.getValue("versions").jsonArray.map { row ->
            val fields = row.jsonObject
            val content = fields.getValue("content")
            val version = Json.decodeFromJsonElement<PlanVersion>(JsonObject(fields + mapOf(
                "content" to JsonPrimitive(content.toString()),
                "recordedAt" to JsonPrimitive(Instant.parse(fields.getValue("recordedAt").jsonPrimitive.content).toEpochMilli()),
            )))
            DatedPlan(version, Json.decodeFromJsonElement<FitnessPlan>(content))
        }
        for (item in fixture.getValue("cases").jsonArray) {
            val data = item.jsonObject
            val key = data.getValue("date").jsonPrimitive.content
            val done = data.getValue("done").takeUnless { it is JsonNull }?.jsonObject?.let {
                PlanCompletion("id", key, it.getValue("planRevision").jsonPrimitive.longOrNull,
                    null, null, "manual", sessionId = it.getValue("sessionId").jsonPrimitive.contentOrNull)
            }
            val day = trainingDay(versions.take(data.getValue("through").jsonPrimitive.int), LocalDate.parse(key), done)
            assertEquals(key, data.getValue("scheduled").jsonPrimitive.booleanOrNull, day.scheduled)
            val triggers = data.getValue("triggers").jsonArray.map { "$key:${it.jsonPrimitive.int}" }
            assertEquals(key, triggers, day.sessions.map { it.id })
            for ((i, task) in day.sessions.withIndex()) {
                assertEquals(triggers.getOrNull(i - 1), task.replacesSessionId)
                assertEquals(task != day.current, task.cancelledAt != null)
            }
        }
    }
}

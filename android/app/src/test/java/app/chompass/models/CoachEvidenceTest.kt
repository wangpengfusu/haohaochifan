package app.chompass.models

import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Test

class CoachEvidenceTest {
    private val data = Json.parseToJsonElement(
        File("../../testdata/parity/coach_memory/evidence.json").readText()
    ).jsonObject

    @Test fun sharedCalendarWindows() {
        for (item in data.getValue("windows").jsonArray) {
            val row = item.jsonObject
            fun text(key: String) = row.getValue(key).jsonPrimitive.content
            val day = Instant.parse(text("at")).atZone(ZoneId.of(text("zone"))).toLocalDate()
            assertEquals(row.getValue("window"), Json.encodeToJsonElement(evidenceWindow(text("query"), day)))
        }
    }

    @Test fun sharedCoverageAndTrainingDenominators() {
        for (item in data.getValue("cases").jsonArray) {
            val row = item.jsonObject
            val days = Json.decodeFromJsonElement<List<DailyEvidence>>(row.getValue("days"))
            val window = evidenceWindow("本周", java.time.LocalDate.parse(days.last().date))
            val result = Json.encodeToJsonElement(summarizeEvidence(window, days)).jsonObject
            for ((key, value) in row.getValue("expected").jsonObject) assertEquals(key, value, result[key])
        }
    }
}

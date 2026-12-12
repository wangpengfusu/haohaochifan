package app.chompass.services.ai

import app.chompass.models.DailyEvidence
import app.chompass.models.EvidenceWindow
import app.chompass.models.summarizeEvidence
import java.time.ZoneId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

fun evidencePrompt(window: EvidenceWindow, days: List<DailyEvidence>, zone: ZoneId): String {
    val evidence = Json.encodeToString(summarizeEvidence(window, days))
    return "Task evidence DATA ($zone). Report logged and confirmed-complete denominators separately. " +
        "Missing is unknown. Count only known scheduled sessions. $evidence"
}

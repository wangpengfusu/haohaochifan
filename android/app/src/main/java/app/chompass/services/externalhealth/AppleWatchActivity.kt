package app.chompass.services.externalhealth

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private const val WATCH_SOURCE = "Apple Watch"
private val namedWatchSource = Regex("""^.+(?:的\s*|['’]s\s+)Apple Watch$""", RegexOption.IGNORE_CASE)

internal data class AppleWatchActivity(
    val steps: Map<LocalDate, Double> = emptyMap(),
    val energy: Map<LocalDate, Double> = emptyMap(),
) {
    companion object {
        fun from(records: List<ExternalHealthRecord>, today: LocalDate, zone: ZoneId): AppleWatchActivity {
            val firstDay = today.minusDays(6)
            val samples = records.mapNotNull { record ->
                val source = record.source.trim()
                if (!source.equals(WATCH_SOURCE, ignoreCase = true) && !namedWatchSource.matches(source)) {
                    return@mapNotNull null
                }
                val expectedUnit = when (record.type) {
                    "steps" -> "count"
                    "active_energy" -> "kcal"
                    else -> return@mapNotNull null
                }
                if (record.unit != expectedUnit || !record.value.isFinite() || record.value < 0.0) return@mapNotNull null
                val time = runCatching { record.instant() }.getOrNull() ?: return@mapNotNull null
                val day = time.atZone(zone).toLocalDate()
                if (day !in firstDay..today) return@mapNotNull null
                Sample(record, time, day)
            }

            // An uploader can change across phone migrations. Keep one device and
            // source together across both charts so overlapping records do not add up.
            val newest = samples.maxWithOrNull(
                compareBy<Sample> { it.time }.thenBy { it.record.device_id }.thenBy { it.record.source },
            )?.record ?: return AppleWatchActivity()
            val steps = mutableMapOf<LocalDate, Double>()
            val energy = mutableMapOf<LocalDate, Double>()
            for (sample in samples) {
                val record = sample.record
                if (record.device_id != newest.device_id || record.source != newest.source) continue
                val metric = if (record.type == "steps") steps else energy
                metric[sample.day] = (metric[sample.day] ?: 0.0) + record.value
            }
            return AppleWatchActivity(steps, energy)
        }
    }

    private data class Sample(val record: ExternalHealthRecord, val time: Instant, val day: LocalDate)
}

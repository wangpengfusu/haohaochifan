package app.chompass.services.externalhealth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AppleWatchActivityTest {
    private val today = LocalDate.parse("2026-12-10")
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test fun `adds only watch samples by local start date and distinguishes missing and zero`() {
        val samples = listOf(
            sample(time = "2026-12-09T15:59:00Z", value = 60.0),
            sample(time = "2026-12-09T16:00:00Z", value = 100.0),
            sample(time = "2026-12-10T05:00:00Z", value = 500.0),
            sample(time = "2026-12-08T05:00:00Z", value = 0.0),
            sample(time = "2026-12-10T05:00:00Z", value = 98.5, type = "active_energy"),
            sample(time = "2026-12-10T05:00:00Z", value = 10_000.0, source = "iPhone"),
            sample(time = "2026-12-10T05:00:00Z", value = 999.0, source = "Watch Importer for Apple Watch"),
            sample(time = "2026-12-10T05:00:00Z", value = 70.0, type = "weight"),
            sample(time = "2026-12-03T15:59:00Z", value = 1000.0),
            sample(time = "2026-12-10T16:00:00Z", value = 1000.0),
        )

        val data = AppleWatchActivity.from(samples, today, zone)

        assertEquals(mapOf(today.minusDays(2) to 0.0, today.minusDays(1) to 60.0, today to 600.0), data.steps)
        assertEquals(mapOf(today to 98.5), data.energy)
    }

    @Test fun `keeps both metrics attached to the latest single upload device`() {
        val data = AppleWatchActivity.from(
            listOf(
                sample(time = "2026-12-10T00:00:00Z", value = 8000.0, device = "old-iphone"),
                sample(time = "2026-12-10T00:15:00Z", value = 170.0, type = "active_energy", device = "old-iphone"),
                sample(time = "2026-12-10T00:30:00Z", value = 1000.0, device = "new-iphone"),
            ), today, zone,
        )

        assertEquals(mapOf(today to 1000.0), data.steps)
        assertTrue(data.energy.isEmpty())
    }

    @Test fun `recognizes named watches already imported from Apple Health`() {
        for (source in listOf("Peng 的 Apple Watch", "Peng的Apple Watch", "Peng's Apple Watch", " Peng’s Apple Watch ")) {
            val data = AppleWatchActivity.from(
                listOf(
                    sample(time = "2026-12-09T08:00:00Z", value = 76.0, source = source),
                    sample(time = "2026-12-09T08:15:00Z", value = 12.0, type = "active_energy", source = source),
                    sample(time = "2026-12-10T05:00:00Z", value = 999.0, source = "Watch Importer for Apple Watch"),
                ), today, zone,
            )
            assertEquals(source, mapOf(today.minusDays(1) to 76.0), data.steps)
            assertEquals(source, mapOf(today.minusDays(1) to 12.0), data.energy)
        }
    }

    private fun sample(
        time: String,
        value: Double,
        type: String = "steps",
        source: String = "Apple Watch",
        device: String = "iphone",
    ) = ExternalHealthRecord(
        id = "fixture", device_id = device, source = source, type = type, value = value,
        unit = if (type == "steps") "count" else "kcal", measured_at = time, end_at = time,
    )
}

package app.chompass.services.externalhealth

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ExternalHealthCodecTest {
    private fun fixture(): String {
        val candidates = listOf("../../testdata", "../testdata", "testdata")
        return candidates.map { File(it, "parity/external_health/page-v1.json") }
            .first { it.exists() }.readText()
    }

    @Test fun `python response matches android contract`() {
        val page = ExternalHealthCodec.decodePage(fixture(), 0)
        assertEquals(4, page.records.size)
        assertEquals(70.5, page.records.first().value, 0.0001)
        assertEquals("2026-12-01T00:00:00Z", page.records.first().instant().toString())
        assertEquals(page.records.first().localId(), page.records.first().copy(value = 72.0).localId())
    }

    @Test fun `bad units values and cursors rejected`() {
        val text = fixture()
        for (bad in listOf(text.replace("\"kg\"", "\"lb\""), text.replace("70.5", "-1"),
            text.replace("\"schema_version\": 1", "\"schema_version\": 2"))) {
            assertTrue(runCatching { ExternalHealthCodec.decodePage(bad, 0) }.isFailure)
        }
        assertTrue(runCatching { ExternalHealthCodec.decodePage(text, 10) }.isFailure)
    }

    @Test fun `cleartext requires private literal address and consent`() {
        assertEquals("http://192.168.1.20:8765", ExternalHealthCodec.address("http://192.168.1.20:8765/", true))
        assertEquals("https://health.example.com", ExternalHealthCodec.address("https://health.example.com", false))
        for ((url, allowed) in listOf("http://192.168.1.20:8765" to false,
            "http://8.8.8.8" to true, "http://example.com" to true,
            "https://user:secret@example.com" to true, "https://example.com/path" to true)) {
            assertTrue(url, runCatching { ExternalHealthCodec.address(url, allowed) }.isFailure)
        }
    }

    @Test fun `changing source resets cached samples and sync progress`() {
        val samples = ExternalHealthCodec.decodePage(fixture(), 0).records
        val old = ExternalHealthState("https://one.example", false, 42, "one", "yesterday", samples)
        assertEquals(old, old.forConnection(old.address, false))
        assertEquals(ExternalHealthState(address = "https://two.example"),
            old.forConnection("https://two.example", false))
    }
}

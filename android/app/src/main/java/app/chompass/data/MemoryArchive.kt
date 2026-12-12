package app.chompass.data

import app.chompass.BuildConfig
import app.chompass.models.CoachMemoryGraph
import app.chompass.models.CoachMemoryState
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

internal class MemoryChanged : IllegalStateException()
internal data class MemoryRestore(val archive: MemoryArchive, val expected: CoachMemoryState)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class MemoryArchive(
    val formatVersion: Int,
    val schemaVersion: Int,
    val sourceSha: String,
    val generatedAt: String,
    val memory: CoachMemoryState,
) {
    @Serializable
    private data class Envelope(val digest: String, val archive: MemoryArchive)

    fun validate() {
        require(formatVersion == 1 && schemaVersion == memory.version && schemaVersion in 1..2)
        Instant.parse(generatedAt)
        require(memory.revision in 0 until Int.MAX_VALUE - 1)
        require(memory.operations.size <= 128)
        require(memory.operations.distinct().size == memory.operations.size)
        val ids = memory.records.map { it.id }.toSet()
        require(ids.size == memory.records.size)
        for (row in memory.records) {
            require(row.id.isNotBlank() && row.status in setOf("active", "superseded", "forgotten"))
            require(row.kind == "preference" || (row.kind == "phase" && row.until != null))
            if (row.status == "forgotten") {
                require(row.key.isEmpty() && row.value.isEmpty() && row.source.isEmpty() && row.assertion == null)
                continue
            }
            require(row.key.isNotBlank() && row.value.isNotBlank())
            require(row.key.length <= 60 && row.value.length <= 400)
            row.assertion?.let { assertion ->
                require(schemaVersion == 2 && assertion.policyVersion == 1)
                require(assertion.targets.all { it in ids && it != row.id })
                require(row.key == CoachMemoryGraph.key(assertion) && row.value == CoachMemoryGraph.label(assertion))
            }
        }
    }

    fun writeTo(output: OutputStream) = Json.encodeToStream(Envelope(archiveDigest(this), this), output)

    companion object {
        fun create(state: CoachMemoryState) =
            MemoryArchive(1, state.version, BuildConfig.SOURCE_SHA, Instant.now().toString(), state).also { it.validate() }

        fun readFrom(input: InputStream): MemoryArchive {
            val envelope = Json.decodeFromStream<Envelope>(input)
            require(archiveDigest(envelope.archive) == envelope.digest)
            return envelope.archive.also { it.validate() }
        }
    }
}

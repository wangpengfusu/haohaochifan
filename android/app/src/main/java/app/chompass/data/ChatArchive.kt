package app.chompass.data

import app.chompass.BuildConfig
import app.chompass.models.ChatMessage
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
internal fun ByteArray.chatDigest(): String = MessageDigest.getInstance("SHA-256").digest(this).hex()

@OptIn(ExperimentalSerializationApi::class)
internal inline fun <reified T> archiveDigest(value: T): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Json.encodeToStream(value, object : OutputStream() {
        override fun write(value: Int) = digest.update(value.toByte())
        override fun write(bytes: ByteArray, offset: Int, length: Int) = digest.update(bytes, offset, length)
    })
    return digest.digest().hex()
}

internal fun ChatMessage.row(sequence: Long, hash: String?) = ChatRow(
    messageId = id.toString(),
    conversationId = LULI_CONVERSATION,
    sequence = sequence,
    role = when (role) {
        ChatMessage.Role.USER -> "user"
        ChatMessage.Role.ASSISTANT -> "assistant"
    },
    content = content,
    timestamp = timestamp.toEpochMilli(),
    localOnly = localOnly,
    memoryContextKey = memoryContextKey,
    attachmentHash = hash,
)

internal fun ChatRow.message(image: String?) = ChatMessage(
    id = UUID.fromString(messageId),
    role = when (role) {
        "user" -> ChatMessage.Role.USER
        "assistant" -> ChatMessage.Role.ASSISTANT
        else -> error("Unsupported chat role")
    },
    content = content,
    timestamp = Instant.ofEpochMilli(timestamp),
    localOnly = localOnly,
    memoryContextKey = memoryContextKey,
    attachmentImageBase64 = image,
)

/** A self-contained chat snapshot. Only the fields in ChatRow and referenced thumbnails travel. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class ChatArchive(
    val formatVersion: Int,
    val schemaVersion: Int,
    val sourceSha: String,
    val generatedAt: String,
    val records: List<ChatRow>,
    val attachments: Map<String, String>,
) {
    @Serializable
    private data class Envelope(val digest: String, val archive: ChatArchive)

    // Hash the same UTF-8 representation as the v1 string format without materializing it.
    fun digest(): String = archiveDigest(this)

    fun encode(): String = Json.encodeToString(Envelope(digest(), this))

    fun writeTo(output: OutputStream) = Json.encodeToStream(Envelope(digest(), this), output)

    companion object {
        fun create(messages: List<ChatMessage>): ChatArchive {
            val images = linkedMapOf<String, String>()
            val rows = messages.mapIndexed { index, message ->
                val hash = message.attachmentImageBase64?.let { image ->
                    val bytes = Base64.getDecoder().decode(image)
                    val key = bytes.chatDigest()
                    images.putIfAbsent(key, Base64.getEncoder().encodeToString(bytes))
                    key
                }
                message.row(index + 1L, hash)
            }
            require(rows.distinctBy { it.messageId }.size == rows.size) { "Duplicate chat ID" }
            return ChatArchive(1, 1, BuildConfig.SOURCE_SHA, Instant.now().toString(), rows, images)
        }

        fun decode(text: String): ChatArchive = validate(Json.decodeFromString<Envelope>(text))

        fun readFrom(input: InputStream): ChatArchive = validate(Json.decodeFromStream<Envelope>(input))

        private fun validate(envelope: Envelope): ChatArchive {
            val archive = envelope.archive
            require(archive.formatVersion == 1 && archive.schemaVersion == 1) { "Unsupported chat archive" }
            require(envelope.digest == archive.digest()) { "Chat snapshot digest mismatch" }
            require(archive.records.mapNotNull { it.attachmentHash }.toSet() == archive.attachments.keys)
            archive.attachments.forEach { (key, encoded) ->
                require(Base64.getDecoder().decode(encoded).chatDigest() == key) { "Invalid chat image" }
            }
            val ids = hashSetOf<UUID>()
            archive.records.forEachIndexed { index, row ->
                require(row.sequence == index + 1L && row.conversationId == LULI_CONVERSATION)
                val id = row.message(null).id
                require(id.toString() == row.messageId && ids.add(id)) { "Invalid or duplicate chat ID" }
            }
            return archive
        }
    }
}

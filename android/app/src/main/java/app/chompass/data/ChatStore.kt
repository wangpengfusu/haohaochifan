package app.chompass.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.room.withTransaction
import app.chompass.models.ChatMessage
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** One writer per database. The reset journal takes precedence over migration and new writes. */
internal class ChatStore(
    internal val database: ChatDatabase,
    internal val snapshot: File,
) {
    private val mutex = Mutex()
    internal val dao = database.chat()
    internal var afterStage: ((String) -> Unit)? = null

    companion object {
        private const val NAME = "luli-chat.db"
        private const val CHUNK_SIZE = 128 * 1024
        private const val BATCH_SIZE = 100
        private val stores = mutableMapOf<String, ChatStore>()

        @Synchronized
        fun get(context: Context): ChatStore {
            val app = context.applicationContext
            return stores.getOrPut(app.getDatabasePath(NAME).canonicalPath) {
                ChatStore(
                    Room.databaseBuilder(app, ChatDatabase::class.java, NAME).build(),
                    File(app.filesDir, "luli-chat-migration-v1.json"),
                )
            }
        }
    }

    suspend fun <T> access(prefs: PreferencesStore, block: suspend (ChatState) -> T): T =
        withContext(Dispatchers.IO) {
            coordinate(prefs) { settings ->
                val current = dao.state()
                val raw = settings[Keys.CHAT_HISTORY]
                val marked = settings[Keys.CHAT_IN_ROOM] == true
                if (marked && current?.active != true) throw IOException("Missing active chat database")
                val state = if (current?.active == true) current else migrate(prefs, raw, current)
                if (!marked || raw != null) {
                    if (raw != null) check(state.sourceFingerprint == raw.toByteArray().chatDigest())
                    prefs.dataStore.edit {
                        check(it[Keys.CHAT_HISTORY] == raw)
                        it.remove(Keys.CHAT_HISTORY)
                        it[Keys.CHAT_IN_ROOM] = true
                    }
                }
                block(state)
            }
        }

    // The wipe holds the food mutex and then takes the chat mutex. Release the latter
    // before requesting recovery so readers can finish an interrupted wipe safely.
    internal suspend fun <T> coordinate(prefs: PreferencesStore, block: suspend (Preferences) -> T): T {
        while (true) {
            mutex.withLock {
                val settings = prefs.dataStore.data.first()
                // Pre-Room versions journalled a full wipe only as a food command.
                // Recover it before importing legacy chat or accepting the first new message.
                val legacyWrite = settings[Keys.CHAT_IN_ROOM] != true && settings[Keys.PENDING_FOOD_WRITE] != null
                if (!legacyWrite && settings[Keys.PENDING_CHAT_RESET] != true) return block(settings)
            }
            prefs.withFoodRead {
                check(prefs.dataStore.data.first()[Keys.PENDING_CHAT_RESET] != true) { "Incomplete chat reset" }
            }
        }
    }

    suspend fun restore(prefs: PreferencesStore, preview: ChatRestore) = withContext(Dispatchers.IO) {
        coordinate(prefs) { settings ->
            if (settings[Keys.CHAT_IN_ROOM] != true || settings[Keys.CHAT_HISTORY] != null ||
                dao.state() != preview.expected) throw ChatChanged()
            replace(preview.archive)
        }
    }

    private fun legacy(prefs: PreferencesStore, raw: String, fingerprint: String): List<ChatMessage> =
        prefs.json.parseToJsonElement(raw).jsonArray.mapIndexed { index, element ->
            // Older rows may omit the defaults. Make those values repeatable across retries.
            val fields = element.jsonObject.toMutableMap()
            if ("id" !in fields) {
                val id = UUID.nameUUIDFromBytes("$fingerprint:$index".toByteArray())
                fields["id"] = JsonPrimitive(id.toString())
            }
            fields.putIfAbsent("timestamp", JsonPrimitive(0L))
            prefs.json.decodeFromJsonElement(ChatMessage.serializer(), JsonObject(fields))
        }

    private suspend fun migrate(prefs: PreferencesStore, raw: String?, previous: ChatState?): ChatState {
        val fingerprint = (raw ?: "[]").toByteArray().chatDigest()
        val archive = if (previous != null) {
            check(previous.sourceVersion == 1 && previous.sourceFingerprint == fingerprint)
            snapshot.inputStream().use { ChatArchive.readFrom(it) }.also {
                check(it.digest() == previous.digest && previous.cursor in 0..it.records.size)
            }
        } else {
            val source = ChatArchive.create(legacy(prefs, raw ?: "[]", fingerprint))
            if (raw != null) writeSnapshot(source)
            source
        }
        var progress = previous ?: ChatState(
            sourceVersion = 1, sourceFingerprint = fingerprint, digest = archive.digest(),
            cursor = 0, active = false, generation = UUID.randomUUID().toString(), lastSequence = 0,
        )
        if (previous == null && raw != null) {
            dao.saveState(progress)
            afterStage?.invoke("snapshot")
        }
        while (progress.cursor < archive.records.size) {
            val end = minOf(progress.cursor + BATCH_SIZE, archive.records.size)
            val batch = archive.records.subList(progress.cursor, end)
            val next = progress.copy(cursor = end, lastSequence = end.toLong())
            database.withTransaction {
                insertRows(batch, archive.attachments)
                dao.saveState(next)
            }
            progress = next
            afterStage?.invoke("batch:$end")
        }
        verify(archive)
        check(prefs.dataStore.data.first()[Keys.CHAT_HISTORY] == raw) { "Chat source changed" }
        afterStage?.invoke("verified")
        val active = progress.copy(active = true)
        database.withTransaction { dao.saveState(active) }
        afterStage?.invoke("activated")
        return active
    }

    private val temporary get() = File(snapshot.parentFile, snapshot.name + ".tmp")

    private fun writeSnapshot(archive: ChatArchive) {
        FileOutputStream(temporary).use { out ->
            archive.writeTo(out)
            out.fd.sync()
        }
        Files.move(temporary.toPath(), snapshot.toPath(), StandardCopyOption.ATOMIC_MOVE)
        check(snapshot.inputStream().use { ChatArchive.readFrom(it) } == archive)
    }

    private suspend fun image(hash: String): ByteArray {
        val metadata = checkNotNull(dao.attachment(hash)) { "Missing chat attachment" }
        val bytes = ByteArray(metadata.byteCount)
        var offset = 0
        dao.chunks(hash).forEachIndexed { index, chunk ->
            check(chunk.part == index && chunk.bytes.size <= bytes.size - offset) { "Invalid chat image chunk" }
            chunk.bytes.copyInto(bytes, offset)
            offset += chunk.bytes.size
        }
        check(offset == bytes.size && bytes.chatDigest() == hash) { "Invalid chat attachment" }
        return bytes
    }

    private suspend fun storeImage(hash: String, bytes: ByteArray) {
        if (dao.attachment(hash) == null) {
            dao.insertAttachment(ChatAttachment(hash, bytes.size))
            for (start in bytes.indices step CHUNK_SIZE) {
                val end = minOf(bytes.size, start + CHUNK_SIZE)
                dao.insertChunk(ChatChunk(hash, start / CHUNK_SIZE, bytes.copyOfRange(start, end)))
            }
        }
        check(image(hash).contentEquals(bytes))
    }

    private suspend fun insertRows(rows: List<ChatRow>, images: Map<String, String>) {
        rows.mapNotNull { it.attachmentHash }.distinct().forEach { hash ->
            storeImage(hash, Base64.getDecoder().decode(images.getValue(hash)))
        }
        rows.forEach { dao.insert(it) }
    }

    private suspend fun verify(archive: ChatArchive) {
        var before = Long.MAX_VALUE
        var remaining = archive.records.size
        while (remaining > 0) {
            val size = minOf(remaining, BATCH_SIZE)
            val batch = dao.before(before, size).asReversed()
            check(batch == archive.records.subList(remaining - size, remaining)) { "Chat row mismatch" }
            before = batch.first().sequence
            remaining -= size
        }
        check(dao.before(before, 1).isEmpty())
        archive.attachments.forEach { (hash, encoded) ->
            check(image(hash).contentEquals(Base64.getDecoder().decode(encoded)))
        }
    }

    suspend fun messages(rows: List<ChatRow>, includeImages: Boolean = true): List<ChatMessage> {
        val images = mutableMapOf<String, String>()
        return rows.map { row ->
            val hash = row.attachmentHash
            val value = if (includeImages && hash != null) {
                images.getOrPut(hash) { Base64.getEncoder().encodeToString(image(hash)) }
            } else null
            row.message(value)
        }
    }

    suspend fun append(state: ChatState, message: ChatMessage) {
        val bytes = message.attachmentImageBase64?.let { Base64.getDecoder().decode(it) }
        val row = message.row(state.lastSequence + 1, bytes?.chatDigest())
        database.withTransaction {
            val old = dao.byId(row.messageId)
            if (old != null) {
                require(row.copy(sequence = old.sequence) == old) { "Conflicting chat ID" }
                return@withTransaction
            }
            if (bytes != null) storeImage(checkNotNull(row.attachmentHash), bytes)
            dao.insert(row)
            dao.saveState(state.copy(lastSequence = row.sequence))
        }
    }

    suspend fun replace(archive: ChatArchive) {
        database.withTransaction {
            dao.deleteMessages()
            database.evidence().clearManifests()
            dao.deleteAttachments()
            insertRows(archive.records, archive.attachments)
            verify(archive)
            afterStage?.invoke("restore")
            dao.saveState(ChatState(
                sourceVersion = 1, sourceFingerprint = "", digest = archive.digest(),
                cursor = archive.records.size, active = true, generation = UUID.randomUUID().toString(),
                lastSequence = archive.records.size.toLong(),
            ))
        }
    }

    fun discardSnapshot() {
        Files.deleteIfExists(temporary.toPath())
        Files.deleteIfExists(snapshot.toPath())
    }

    /** Called with the food reset journal present, including when legacy JSON is unreadable. */
    suspend fun reset() = withContext(Dispatchers.IO) {
        mutex.withLock {
            discardSnapshot()
            Files.deleteIfExists(planSnapshot.toPath())
            Files.deleteIfExists(planTemporary.toPath())
            database.withTransaction {
                database.plans().clear()
                database.evidence().clearCoverage()
                replace(ChatArchive.create(emptyList()))
            }
        }
    }

    val planSnapshot get() = File(snapshot.parentFile, "luli-plans-migration-v1.json")
    val planTemporary get() = File(snapshot.parentFile, "luli-plans-migration-v1.json.tmp")
}

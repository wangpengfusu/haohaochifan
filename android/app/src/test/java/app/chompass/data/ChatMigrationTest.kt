package app.chompass.data

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import app.chompass.models.ChatMessage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ChatMigrationTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val name = "chat-${UUID.randomUUID()}"
    private val snapshot get() = File(app.filesDir, "$name.json")
    private lateinit var job: kotlinx.coroutines.CompletableJob
    private lateinit var prefs: PreferencesStore
    private lateinit var store: ChatStore
    private lateinit var repo: ChatRepository

    @Before fun open() {
        job = SupervisorJob()
        prefs = PreferencesStore(app, PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + job),
            produceFile = { File(app.filesDir, "$name.preferences_pb") },
        ))
        store = ChatStore(Room.databaseBuilder(app, ChatDatabase::class.java, name).build(), snapshot)
        repo = ChatRepository(prefs, store)
    }

    @After fun close() = runBlocking {
        job.cancelAndJoin()
        store.database.close()
    }

    private fun message(i: Int, photo: String? = null) = ChatMessage(
        role = if (i % 2 == 0) ChatMessage.Role.USER else ChatMessage.Role.ASSISTANT,
        content = "Message $i",
        timestamp = Instant.ofEpochMilli(1_000L - i / 2),
        localOnly = i % 5 == 0,
        memoryContextKey = "memory-$i",
        attachmentImageBase64 = photo,
    )

    private suspend fun reject(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected a failed operation")
        } catch (error: Exception) {
            assertTrue(error is IOException || error is IllegalArgumentException || error is IllegalStateException)
        }
    }

    @Test fun resumesEachDurableStageAndKeepsTheFirstPostMigrationWrite() = runBlocking {
        val photo = Base64.getEncoder().encodeToString(ByteArray(180_000) { it.toByte() })
        val source = List(207) { message(it, if (it % 100 == 0) photo else null) }
        val raw = Json.encodeToString(source)
        prefs.dataStore.edit { it[Keys.CHAT_HISTORY] = raw }
        for (boundary in listOf("snapshot", "batch:100", "batch:200", "verified", "activated")) {
            store.afterStage = { if (it == boundary) throw IOException(boundary) }
            try {
                repo.recent().first()
                fail("Missed interruption at $boundary")
            } catch (failure: IOException) {
                assertEquals(boundary, failure.message)
            }
            assertEquals(raw, prefs.rawSnapshot()[Keys.CHAT_HISTORY])
            assertEquals(boundary == "activated", store.dao.state()?.active)
            close()
            open()
        }
        val extra = message(208)
        repo.append(extra)
        assertNull(prefs.rawSnapshot()[Keys.CHAT_HISTORY])
        assertEquals(true, prefs.rawSnapshot()[Keys.CHAT_IN_ROOM])
        val recovery = ChatArchive.decode(snapshot.readText())
        assertEquals(source, recovery.records.map { it.message(it.attachmentHash?.let(recovery.attachments::getValue)) })
        close()
        open()
        assertEquals(source + extra, repo.messages.first())
        assertEquals(source[100], repo.getById(source[100].id))
        assertEquals(1, ChatArchive.decode(repo.exportArchive()).attachments.size)
    }

    @Test fun cursorOrderSurvivesTiedTimesAndAppendButExpiresOnReplace() = runBlocking {
        val source = List(85) { message(it) }
        repo.replaceAll(source)
        val recent = repo.recent().first()
        assertEquals(source.takeLast(40), recent.messages)
        repo.append(message(85))
        val older = requireNotNull(repo.older(requireNotNull(recent.older)))
        val first = requireNotNull(repo.older(requireNotNull(older.older)))
        assertNull(first.older)
        assertEquals(source, first.messages + older.messages + recent.messages)
        repo.replaceAll(source)
        assertNull(repo.older(requireNotNull(recent.older)))
        assertEquals(source.takeLast(20), repo.contextMessages())
        assertTrue(repo.contextMessages(0).isEmpty())
        reject { repo.contextMessages(-1) }
    }

    @Test fun malformedLegacySourceIsPreservedAndRetryDoesNotDuplicateIds() = runBlocking {
        val raw = """[{"role":"user","content":"old"},{}]"""
        prefs.dataStore.edit { it[Keys.CHAT_HISTORY] = raw }
        reject { repo.append(message(1)) }
        assertEquals(raw, prefs.rawSnapshot()[Keys.CHAT_HISTORY])
        assertNull(store.dao.state())
        prefs.dataStore.edit { it[Keys.CHAT_HISTORY] = """[{"role":"user","content":"old"}]""" }
        val recovered = repo.messages.first().single()
        assertEquals(Instant.EPOCH, recovered.timestamp)
        close()
        open()
        repo.append(recovered)
        reject { repo.append(recovered.copy(content = "changed")) }
        assertEquals(listOf(recovered), repo.messages.first())
    }

    @Test fun corruptSnapshotOrChangedSourceCannotActivateAnIncompleteImport() = runBlocking {
        val raw = Json.encodeToString(List(110) { message(it) })
        prefs.dataStore.edit { it[Keys.CHAT_HISTORY] = raw }
        store.afterStage = { if (it == "batch:100") throw IOException("stop") }
        reject { repo.messages.first() }
        val valid = snapshot.readText()
        snapshot.writeText(valid.replace("Message 1", "changed"))
        reject { repo.messages.first() }
        assertEquals(100, store.dao.state()?.cursor)
        snapshot.writeText(valid)
        prefs.dataStore.edit { it[Keys.CHAT_HISTORY] = "[]" }
        reject { repo.messages.first() }
        assertEquals(false, store.dao.state()?.active)
        prefs.dataStore.edit { it[Keys.CHAT_HISTORY] = raw }
        assertEquals(110, repo.messages.first().size)
    }

    @Test fun streamingArchiveMatchesTheV1Utf8EnvelopeAndRejectsTruncation() = runBlocking {
        val photo = Base64.getEncoder().encodeToString(ByteArray(150_000) { it.toByte() })
        val row = message(0, photo).copy(content = "早餐🥣\n牛奶和鸡蛋")
        repo.append(row)
        val archive = repo.exportSnapshot()
        val v1Digest = Json.encodeToString(archive).toByteArray().chatDigest()
        assertEquals(v1Digest, archive.digest())
        val bytes = ByteArrayOutputStream().also { archive.writeTo(it) }.toByteArray()
        assertArrayEquals(archive.encode().toByteArray(), bytes)
        val decoded = bytes.inputStream().use { ChatArchive.readFrom(it) }
        repo.clear()
        repo.confirmRestore(repo.previewRestore(decoded))
        assertEquals(listOf(row), repo.messages.first())
        reject { bytes.inputStream(0, bytes.size - 1).use { ChatArchive.readFrom(it) } }
    }

    @Test fun archiveRoundTripIncludesLargeSharedThumbnailAndRollsBackFailedRestore() = runBlocking {
        val photo = Base64.getEncoder().encodeToString(ByteArray(2_300_000) { it.toByte() })
        val source = listOf(message(0, photo), message(1), message(2, photo))
        repo.append(source[0])
        repo.append(source[1])
        repo.append(source[2])
        val archive = repo.exportArchive()
        val hash = ChatArchive.decode(archive).attachments.keys.single()
        assertTrue(store.dao.chunks(hash).size > 1)
        assertEquals(source, repo.contextMessages())
        repo.clear()
        assertTrue(store.dao.chunks(hash).isEmpty())
        assertNull(store.dao.attachment(hash))
        val newer = message(4)
        repo.append(newer)
        reject { repo.restoreArchive(archive.replace("Message 0", "invalid")) }
        reject { repo.restoreArchive(archive.replace("\"formatVersion\":1", "\"formatVersion\":2")) }
        store.afterStage = { if (it == "restore") throw IOException("stop") }
        reject { repo.restoreArchive(archive) }
        close()
        open()
        assertEquals(listOf(newer), repo.messages.first())
        repo.restoreArchive(archive)
        assertEquals(source, repo.messages.first())
        repo.clear()
        close()
        open()
        assertTrue(repo.messages.first().isEmpty())
    }

    @Test fun activeMarkerRefusesAnUnexpectedEmptyDatabase() = runBlocking {
        val original = message(1)
        repo.append(original)
        val backup = repo.exportArchive()
        close()
        assertTrue(app.deleteDatabase(name))
        open()
        reject { repo.messages.first() }
        reject { repo.append(message(2)) }
        repo.restoreArchive(backup)
        assertEquals(listOf(original), repo.messages.first())
    }

    @Test fun turnUsesMatchingNonLocalHistoryAndRejectsRepliesAfterRestore() = runBlocking {
        val messages = List(25) { message(it, "AQID").copy(memoryContextKey = if (it == 8) "old" else "key") }
        repo.replaceAll(messages)
        val turn = repo.turn(messages.last().id, "key")
        val expected = messages.takeLast(20).dropLast(1).filter { !it.localOnly && it.memoryContextKey == "key" }
        assertEquals(expected.map { it.copy(attachmentImageBase64 = null) }, turn.history)
        repo.checkTurn(turn)
        repo.restoreArchive(repo.exportArchive())
        reject { repo.checkTurn(turn) }
        reject { repo.appendReply(turn, message(25)) { fail("Stale draft") } }
        assertEquals(messages, repo.messages.first())
        val next = repo.turn(messages.last().id, "key")
        val reply = message(25)
        repo.appendReply(next, reply) {}
        assertEquals(reply.id.toString(), repo.lastMessageId())
    }

    @Test fun previewExpiresWhenConversationChangesOrSameLengthChatIsRestored() = runBlocking {
        val original = message(1)
        repo.append(original)
        val archive = repo.exportArchive()
        val stale = repo.previewRestore(archive)
        val extra = message(2)
        repo.append(extra)
        reject { repo.confirmRestore(stale) }
        assertEquals(listOf(original, extra), repo.messages.first())
        val replacement = repo.previewRestore(archive)
        repo.replaceAll(listOf(message(3), message(4)))
        reject { repo.confirmRestore(replacement) }
        repo.confirmRestore(repo.previewRestore(archive))
        assertEquals(listOf(original), repo.messages.first())
    }

    @Test fun corruptAttachmentPreventsExportAndDoesNotBlockHealthyArchiveRepair() = runBlocking {
        val row = message(1, "AQID")
        repo.append(row)
        val backup = repo.exportArchive()
        val hash = ChatArchive.decode(backup).attachments.keys.single()
        store.dao.insertChunk(ChatChunk(hash, 1, byteArrayOf(0)))
        reject { repo.exportArchive() }
        repo.restoreArchive(backup)
        assertEquals(row, repo.getById(row.id))
    }

    @Test fun pendingPreRoomWipeCompletesBeforeTheFirstNewMessage() = runBlocking {
        val chat = ChatRepository(prefs)
        prefs.dataStore.edit {
            it[Keys.CHAT_HISTORY] = Json.encodeToString(listOf(message(0)))
            it[Keys.PENDING_FOOD_WRITE] = Json.encodeToString(FoodWriteCommand(replaceAll = true, resetSettings = true))
        }
        val next = message(1)
        chat.append(next)
        assertNull(prefs.rawSnapshot()[Keys.PENDING_FOOD_WRITE])
        assertNull(prefs.rawSnapshot()[Keys.CHAT_HISTORY])
        assertFalse(prefs.chatStore.snapshot.exists())
        assertEquals(listOf(next), prefs.chatHistory.first())
    }

    @Test fun multipleFacadesObserveConcurrentAppendsAndResetReplay() = runBlocking {
        val shared = PreferencesStore(app, prefs.dataStore)
        val chat = ChatRepository(shared)
        val source = List(50) { message(it) }
        shared.setChatHistory(source)
        val emitted = Channel<ChatPage>(Channel.CONFLATED)
        val observer = launch { chat.recent().collect { emitted.send(it) } }
        try {
            assertEquals(source.takeLast(40), withTimeout(10_000) { emitted.receive().messages })
            val added = List(20) { message(it + 50) }
            added.map { row ->
                async(Dispatchers.IO) { ChatRepository(PreferencesStore(app, prefs.dataStore)).append(row) }
            }.awaitAll()
            val snapshot = shared.chatHistory.first()
            assertEquals(70, snapshot.size)
            assertEquals((source + added).toSet(), snapshot.toSet())
            shared.foodPersistence.afterStage = { if (it == "chat-cleared") throw IOException("stop") }
            reject { shared.clearAll() }
            shared.foodPersistence.afterStage = null
            val next = message(90)
            chat.append(next)
            assertEquals(listOf(next), shared.chatHistory.first())
            withTimeout(10_000) {
                while (emitted.receive().messages != listOf(next)) { /* drain earlier emissions */ }
            }
            assertNull(shared.rawSnapshot()[Keys.PENDING_FOOD_WRITE])
            assertFalse(shared.chatStore.snapshot.exists())
        } finally {
            shared.foodPersistence.afterStage = null
            observer.cancelAndJoin()
        }
    }
}

package app.chompass.data

import androidx.room.withTransaction
import app.chompass.models.ChatMessage
import app.chompass.models.FitnessPlan
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

internal data class ChatCursor(val generation: String, val before: Long)

internal data class ChatPage(
    val messages: List<ChatMessage>,
    val older: ChatCursor?,
    val generation: String,
)

internal class ChatChanged : IllegalStateException("Chat history changed")
internal class ChatRestore(val archive: ChatArchive, val expected: ChatState?)
internal class ChatTurn(val expected: ChatState, val history: List<ChatMessage>)

/** The conversation, archive and legacy preferences facade share one Room writer. */
class ChatRepository internal constructor(
    private val prefs: PreferencesStore,
    private val store: ChatStore,
) {
    constructor(prefs: PreferencesStore) : this(prefs, prefs.chatStore)

    private fun <T> observe(read: suspend (ChatState) -> T): Flow<T> = flow {
        store.access(prefs) { Unit }
        emitAll(store.dao.changes().filterNotNull().map { store.access(prefs, read) })
    }

    /** Full-history compatibility API for callers that need a complete snapshot. */
    val messages: Flow<List<ChatMessage>> = observe { readAll() }

    private suspend fun readAll(): List<ChatMessage> {
        val result = mutableListOf<ChatMessage>()
        var before = Long.MAX_VALUE
        while (true) {
            val rows = store.dao.before(before, 100)
            result += store.messages(rows)
            if (rows.size < 100) break
            before = rows.last().sequence
        }
        return result.asReversed()
    }

    internal fun recent(limit: Int = 40): Flow<ChatPage> = observe { state ->
        page(state, Long.MAX_VALUE, limit)
    }

    internal suspend fun older(cursor: ChatCursor, limit: Int = 40): ChatPage? = store.access(prefs) { state ->
        if (cursor.generation == state.generation) page(state, cursor.before, limit) else null
    }

    private suspend fun page(state: ChatState, before: Long, limit: Int): ChatPage {
        require(limit in 1..100)
        val rows = store.dao.before(before, limit + 1)
        val visible = rows.take(limit).asReversed()
        val older = if (rows.size > limit) ChatCursor(state.generation, visible.first().sequence) else null
        return ChatPage(store.messages(visible), older, state.generation)
    }

    suspend fun getById(id: UUID): ChatMessage? = store.access(prefs) {
        store.dao.byId(id.toString())?.let { store.messages(listOf(it)).single() }
    }

    suspend fun append(message: ChatMessage) {
        store.access(prefs) { state -> store.append(state, message) }
    }

    suspend fun replaceAll(messages: List<ChatMessage>) {
        store.access(prefs) {
            store.replace(ChatArchive.create(messages))
            if (messages.isEmpty()) store.discardSnapshot()
        }
    }

    suspend fun clear() = replaceAll(emptyList())

    suspend fun contextMessages(limit: Int = 20): List<ChatMessage> = store.access(prefs) {
        require(limit >= 0)
        store.messages(store.dao.before(Long.MAX_VALUE, limit).asReversed())
    }

    internal suspend fun lastMessageId(): String? = store.access(prefs) {
        store.dao.before(Long.MAX_VALUE, 1).firstOrNull()?.messageId
    }

    /** Keep the existing 20-row model window, omitting the current input and all thumbnails. */
    internal suspend fun turn(inputId: UUID, historyKey: String): ChatTurn = store.access(prefs) { state ->
        val rows = store.dao.before(Long.MAX_VALUE, 20)
        if (rows.firstOrNull()?.messageId != inputId.toString()) throw ChatChanged()
        val history = rows.drop(1).filter { !it.localOnly && it.memoryContextKey == historyKey }
        ChatTurn(state, store.messages(history.asReversed(), includeImages = false))
    }

    internal suspend fun checkTurn(turn: ChatTurn) = store.access(prefs) {
        if (it != turn.expected) throw ChatChanged()
    }

    internal suspend fun appendReply(
        turn: ChatTurn,
        message: ChatMessage,
        draft: FitnessPlan? = null,
        baseline: PlanBaseline? = null,
    ) {
        store.access(prefs) { state ->
            if (state != turn.expected) throw ChatChanged()
            if (draft == null) {
                store.database.withTransaction {
                    if (baseline?.dependencies != null) prefs.requireCurrent(checkNotNull(store.database.plans().state()), baseline)
                    store.append(state, message)
                }
            } else {
                PlanStore(prefs, store).withChat(state, message) {
                    prefs.propose(it, draft, requireNotNull(baseline), null)
                }
            }
        }
    }

    internal suspend fun clearWithDraft() {
        store.access(prefs) { state ->
            PlanStore(prefs, store).withChat(state, null) { it.copy(draft = null, proposal = null) }
            store.discardSnapshot()
        }
    }

    internal suspend fun exportSnapshot(): ChatArchive = store.access(prefs) { ChatArchive.create(readAll()) }

    suspend fun exportArchive(): String = withContext(Dispatchers.IO) { exportSnapshot().encode() }

    internal suspend fun previewRestore(text: String): ChatRestore =
        previewRestore(withContext(Dispatchers.IO) { ChatArchive.decode(text) })

    internal suspend fun previewRestore(archive: ChatArchive): ChatRestore {
        // A confirmed archive can also repair an absent database after a partial device restore.
        val settings = prefs.rawSnapshot()
        if (settings[Keys.CHAT_IN_ROOM] == true && store.dao.state() == null) {
            return ChatRestore(archive, null)
        }
        return store.access(prefs) { ChatRestore(archive, it) }
    }

    internal suspend fun confirmRestore(preview: ChatRestore) = store.restore(prefs, preview)

    suspend fun restoreArchive(text: String) {
        confirmRestore(previewRestore(text))
    }
}

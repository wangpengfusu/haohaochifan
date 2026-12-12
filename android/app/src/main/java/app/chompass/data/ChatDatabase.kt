package app.chompass.data

import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

internal const val LULI_CONVERSATION = "luli"

@Serializable
@Entity(
    tableName = "chat_messages",
    indices = [Index("conversationId", "sequence", unique = true), Index("attachmentHash")],
    foreignKeys = [ForeignKey(
        entity = ChatAttachment::class,
        parentColumns = ["contentHash"],
        childColumns = ["attachmentHash"],
    )],
)
internal data class ChatRow(
    @PrimaryKey val messageId: String,
    val conversationId: String,
    val sequence: Long,
    val role: String,
    val content: String,
    val timestamp: Long,
    val localOnly: Boolean,
    val memoryContextKey: String,
    val attachmentHash: String?,
)

@Entity(tableName = "chat_attachments")
internal data class ChatAttachment(
    @PrimaryKey val contentHash: String,
    val byteCount: Int,
)

// Keep individual SQLite rows small even for legacy images larger than a CursorWindow.
@Entity(
    tableName = "chat_attachment_chunks",
    primaryKeys = ["contentHash", "part"],
    foreignKeys = [ForeignKey(
        entity = ChatAttachment::class,
        parentColumns = ["contentHash"],
        childColumns = ["contentHash"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal class ChatChunk(val contentHash: String, val part: Int, val bytes: ByteArray)

@Entity(tableName = "chat_migration_state")
internal data class ChatState(
    @PrimaryKey val conversationId: String = LULI_CONVERSATION,
    val sourceVersion: Int,
    val sourceFingerprint: String,
    val digest: String,
    val cursor: Int,
    val active: Boolean,
    val generation: String,
    val lastSequence: Long,
)

@Dao
internal interface ChatDao {
    @Query("SELECT * FROM chat_migration_state WHERE conversationId = :conversation")
    suspend fun state(conversation: String = LULI_CONVERSATION): ChatState?

    @Query("SELECT * FROM chat_migration_state WHERE conversationId = :conversation AND active = 1")
    fun changes(conversation: String = LULI_CONVERSATION): Flow<ChatState?>

    @Upsert
    suspend fun saveState(state: ChatState)

    @Query("SELECT * FROM chat_messages WHERE messageId = :id")
    suspend fun byId(id: String): ChatRow?

    @Query("""
        SELECT * FROM chat_messages
        WHERE conversationId = :conversation AND sequence < :before
        ORDER BY sequence DESC LIMIT :limit
    """)
    suspend fun before(before: Long, limit: Int, conversation: String = LULI_CONVERSATION): List<ChatRow>

    @Query("SELECT * FROM chat_attachments WHERE contentHash = :hash")
    suspend fun attachment(hash: String): ChatAttachment?

    @Query("SELECT * FROM chat_attachment_chunks WHERE contentHash = :hash ORDER BY part")
    suspend fun chunks(hash: String): List<ChatChunk>

    @Insert
    suspend fun insert(row: ChatRow)

    @Insert
    suspend fun insertAttachment(attachment: ChatAttachment)

    @Insert
    suspend fun insertChunk(chunk: ChatChunk)

    @Query("DELETE FROM chat_messages")
    suspend fun deleteMessages()

    @Query("DELETE FROM chat_attachments")
    suspend fun deleteAttachments()
}

@Database(
    entities = [
        ChatRow::class, ChatAttachment::class, ChatChunk::class, ChatState::class,
        PlanState::class, PlanVersion::class, PlanReceipt::class, PlanCompletion::class, TrainingFeedback::class,
        FoodRow::class, FoodTotal::class, RevisionRow::class, NutritionEffect::class, FoodState::class,
        DiaryCoverage::class, ContextManifest::class, MealRow::class, MealReceipt::class,
    ],
    version = 6,
    autoMigrations = [
        AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6),
    ],
    exportSchema = true,
)
internal abstract class ChatDatabase : RoomDatabase() {
    abstract fun chat(): ChatDao
    abstract fun plans(): PlanDao
    abstract fun food(): FoodDao
    abstract fun evidence(): EvidenceDao
    abstract fun meals(): MealDao
}

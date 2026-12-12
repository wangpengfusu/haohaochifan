package app.chompass.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

// Keep the original JSON for plan/profile. Existing proposal hashes depend on these exact bytes.
@Serializable
@Entity(tableName = "plan_state")
internal data class PlanState(
    @PrimaryKey val id: Int = 1,
    val token: String = UUID.randomUUID().toString(),
    val lineage: String = UUID.randomUUID().toString(),
    val plan: String? = null,
    val profile: String? = null,
    val guide: String? = null,
    val draft: String? = null,
    val proposal: String? = null,
    val onboarded: Boolean = false,
    val planRevision: Long = 0,
    val profileRevision: Long = 0,
) {
    fun withPlan(value: String?) =
        if (plan == value) this else copy(plan = value, planRevision = planRevision + 1)

    fun withProfile(value: String?) =
        if (profile == value) this else copy(profile = value, profileRevision = profileRevision + 1)

    fun baseline() = PlanBaseline(
        planRevision, profileRevision, plan.orEmpty().toByteArray().chatDigest(),
        profile.orEmpty().toByteArray().chatDigest(), lineage,
    )
}

@Serializable
@Entity(tableName = "plan_receipts")
data class PlanReceipt(@PrimaryKey val operationId: String, val payloadHash: String, val planRevision: Long)

@Serializable
@Entity(tableName = "plan_revisions", indices = [Index("validFrom")])
internal data class PlanVersion(
    @PrimaryKey override val revision: Long,
    val content: String?,
    override val validFrom: String,
    override val zone: String,
    override val recordedAt: Long,
    override val source: String,
    override val validTo: String? = null,
    val basedOn: Long? = null,
) : TrainingRevision {
    companion object {
        fun current(state: PlanState, source: String): PlanVersion {
            val zone = ZoneId.systemDefault()
            return PlanVersion(state.planRevision, state.plan, LocalDate.now(zone).toString(),
                zone.id, System.currentTimeMillis(), source)
        }
    }
}

@Serializable
@Entity(tableName = "session_completions", indices = [Index("localDate", "revokedAt")])
internal data class PlanCompletion(
    @PrimaryKey val id: String,
    val localDate: String,
    override val planRevision: Long?,
    val recordedAt: Long?,
    val zone: String?,
    val evidenceType: String,
    val revokedAt: Long? = null,
    override val sessionId: String? = null,
) : TrainingCheckIn

@Serializable
@Entity(tableName = "training_feedback")
internal data class TrainingFeedback(
    @PrimaryKey val id: String,
    val localDate: String,
    override val planRevision: Long,
    val outcome: String,
    val reason: String,
    val fit: String,
    val minutes: Int?,
    val updatedAt: Long,
) : TrainingCheckIn {
    override val sessionId get() = id
}

@Dao
internal interface PlanDao {
    @Query("SELECT * FROM training_feedback ORDER BY id")
    suspend fun feedback(): List<TrainingFeedback>

    @Upsert suspend fun putFeedback(rows: List<TrainingFeedback>)

    @Query("DELETE FROM training_feedback")
    suspend fun clearFeedback()

    @Query("SELECT * FROM plan_state WHERE id = 1")
    suspend fun state(): PlanState?

    @Query("SELECT * FROM plan_state WHERE id = 1")
    fun observe(): Flow<PlanState?>

    @Upsert
    suspend fun save(state: PlanState)

    @Insert
    suspend fun insertVersions(rows: List<PlanVersion>)

    @Query("SELECT * FROM plan_revisions ORDER BY revision")
    suspend fun versions(): List<PlanVersion>

    @Insert
    suspend fun insertReceipts(rows: List<PlanReceipt>)

    @Query("SELECT * FROM plan_receipts WHERE operationId = :id")
    suspend fun receipt(id: String): PlanReceipt?

    @Query("SELECT * FROM plan_receipts ORDER BY operationId")
    suspend fun receipts(): List<PlanReceipt>

    @Insert
    suspend fun insertCompletions(rows: List<PlanCompletion>)

    @Query("SELECT * FROM session_completions ORDER BY id")
    suspend fun completions(): List<PlanCompletion>

    @Query("SELECT localDate FROM session_completions WHERE revokedAt IS NULL")
    fun doneDates(): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM session_completions WHERE localDate = :day AND revokedAt IS NULL)")
    suspend fun isCompleted(day: String): Boolean

    @Query("UPDATE session_completions SET revokedAt = :at WHERE localDate = :day AND revokedAt IS NULL")
    suspend fun revoke(day: String, at: Long)

    @Query("DELETE FROM plan_receipts")
    suspend fun deleteReceipts()

    @Query("DELETE FROM plan_revisions")
    suspend fun deleteVersions()

    @Query("DELETE FROM session_completions")
    suspend fun deleteCompletions()

    @Query("DELETE FROM plan_state")
    suspend fun deleteState()

    suspend fun clear() {
        deleteReceipts()
        deleteVersions()
        deleteCompletions()
        clearFeedback()
        deleteState()
    }
}

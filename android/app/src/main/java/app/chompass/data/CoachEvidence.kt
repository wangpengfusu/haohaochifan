package app.chompass.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.withTransaction
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "diary_coverage")
internal data class DiaryCoverage(
    @PrimaryKey val date: String,
    val status: String,
    val source: String,
    val updatedAt: String,
) {
    fun validate() {
        LocalDate.parse(date)
        Instant.parse(updatedAt)
        require(status in setOf("complete", "partial", "unknown", "fasted") && source == "user")
    }
}

@Entity(tableName = "context_manifests")
internal data class ContextManifest(
    @PrimaryKey val requestId: String,
    val turnId: String,
    val generatedAt: Long,
    val content: String,
)

@Dao
internal interface EvidenceDao {
    @Query("SELECT * FROM diary_coverage WHERE date = :date")
    fun observe(date: String): Flow<DiaryCoverage?>

    @Query("SELECT * FROM diary_coverage ORDER BY date")
    suspend fun coverage(): List<DiaryCoverage>

    @Query("SELECT * FROM diary_coverage WHERE date >= :start AND date < :end")
    suspend fun coverageBetween(start: String, end: String): List<DiaryCoverage>

    @Upsert
    suspend fun save(rows: List<DiaryCoverage>)

    @Query("DELETE FROM diary_coverage")
    suspend fun clearCoverage()

    @Query("DELETE FROM diary_coverage WHERE date = :date")
    suspend fun invalidate(date: String)

    @Insert
    suspend fun record(row: ContextManifest)

    @Query("DELETE FROM context_manifests WHERE rowid NOT IN (SELECT rowid FROM context_manifests ORDER BY rowid DESC LIMIT 100)")
    suspend fun prune()

    @Query("SELECT * FROM context_manifests ORDER BY rowid")
    suspend fun manifests(): List<ContextManifest>

    @Query("DELETE FROM context_manifests")
    suspend fun clearManifests()
}

internal suspend fun PreferencesStore.markCoverage(day: LocalDate, status: String) = withFoodRead {
    val mark = DiaryCoverage(day.toString(), status, "user", Instant.now().toString())
    mark.validate()
    require(day <= LocalDate.now())
    val database = chatStore.database
    database.withTransaction {
        val state = diary.state()
        val meals = diary.range(day, day).any { !it.planned }
        if (status == "fasted" || status == "complete") require(!database.meals().hasNote(day.toString()))
        if (status == "fasted") require(!meals)
        if (status == "complete") require(meals)
        database.evidence().save(listOf(mark))
        diary.dao.save(state.copy(token = UUID.randomUUID().toString()))
    }
    foodPersistence.publish()
}

@Serializable
data class CoachDependencies(
    val epoch: Long,
    val diaryToken: String,
    val day: String,
    val zone: String,
    val memoryKey: String,
    val untrackedHash: String,
    val checkinsHash: String,
    val guideHash: String,
)

internal suspend fun PreferencesStore.coachDependencies(state: PlanState): CoachDependencies {
    val food = checkNotNull(diary.dao.state())
    val zone = ZoneId.systemDefault()
    return CoachDependencies(
        food.epoch, food.token, LocalDate.now(zone).toString(), zone.id,
        CoachMemoryRepository(this).current().contextKey(System.currentTimeMillis()),
        archiveDigest(untrackedDays.first().sorted()),
        archiveDigest(plans.dao.completions().filter { it.revokedAt == null }) + archiveDigest(plans.dao.feedback()),
        state.guide.orEmpty().toByteArray().chatDigest(),
    )
}

internal suspend fun PreferencesStore.coachBaseline(): PlanBaseline {
    withFoodRead { Unit }
    return plans.read { state -> state.baseline().copy(dependencies = coachDependencies(state)) }
}

internal suspend fun PreferencesStore.requireCurrent(state: PlanState, baseline: PlanBaseline) {
    if (baseline.copy(dependencies = null) != state.baseline() ||
        (baseline.dependencies != null && baseline.dependencies != coachDependencies(state))) throw PlanConflict()
}

/** Collection and diary locks are held first. Serialize the final check with plan edits. */
internal suspend fun PreferencesStore.withCoachGuardLocked(expected: PlanBaseline?, write: suspend () -> Unit) {
    if (expected == null) return write()
    if (expected.dependencies == null) throw PlanConflict()
    plans.read { state ->
        requireCurrent(state, expected)
        write()
    }
}

internal suspend fun PreferencesStore.coachDiagnostics(): String {
    val records = chatStore.database.evidence().manifests()
    val output = org.json.JSONArray()
    for (record in records) {
        val data = org.json.JSONObject(record.content)
        output.put(org.json.JSONObject().apply {
            put("requestId", record.requestId)
            put("turnId", record.turnId)
            put("generatedAt", record.generatedAt)
            put("round", data.optInt("round"))
            put("attempt", data.optInt("attempt"))
            put("sourceCount", data.optJSONArray("sourceRefs")?.length() ?: 0)
            put("omittedCount", data.optJSONArray("omissions")?.length() ?: 0)
            put("budget", data.getJSONObject("budget"))
        })
    }
    return output.toString()
}

internal suspend fun PreferencesStore.recordManifest(row: ContextManifest, baseline: PlanBaseline) {
    plans.read { state ->
        chatStore.database.withTransaction {
            requireCurrent(state, baseline)
            val dao = chatStore.database.evidence()
            dao.record(row)
            dao.prune()
        }
    }
}

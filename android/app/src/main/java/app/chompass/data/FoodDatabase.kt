package app.chompass.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.serialization.Serializable

@Entity(tableName = "food_entries", indices = [Index("localDate", "occurredAt", "id"), Index("occurredAt")])
internal data class FoodRow(
    @PrimaryKey val id: String,
    val occurredAt: Long,
    val localDate: String,
    val content: String,
)

@Entity(tableName = "daily_aggregates")
internal data class FoodTotal(
    @PrimaryKey val localDate: String,
    val zone: String,
    val calculationVersion: Int,
    val sourceEpoch: Long,
    val content: String,
)

@Entity(tableName = "entity_revisions", primaryKeys = ["kind", "entityId"])
internal data class RevisionRow(
    val kind: String,
    val entityId: String,
    val updatedAt: String,
    val deletedAt: String?,
) {
    fun value() = SyncRevision(updatedAt, deletedAt, kind)
}

@Serializable
@Entity(tableName = "pending_effects")
internal data class NutritionEffect(
    @PrimaryKey val entityId: String,
    val effectId: String,
    val action: String,
    val revision: String,
)

@Entity(tableName = "food_state")
internal data class FoodState(
    @PrimaryKey val id: Int = 1,
    val epoch: Long,
    val zone: String,
    val calculationVersion: Int,
    val analysis: String?,
    val input: String?,
    val sourceDigest: String,
    val lastOperation: String? = null,
    val token: String,
)

internal data class FoodMoment(val position: Long, val id: String, val occurredAt: Long)

@Dao
internal interface FoodDao {
    @Query("SELECT * FROM food_state WHERE id = 1")
    suspend fun state(): FoodState?

    @Upsert
    suspend fun save(state: FoodState)

    @Query("SELECT * FROM food_entries WHERE id = :id")
    suspend fun entry(id: String): FoodRow?

    @Query("SELECT * FROM food_entries WHERE id IN (:ids)")
    suspend fun entries(ids: List<String>): List<FoodRow>

    @Query("SELECT rowid AS position, id, occurredAt FROM food_entries WHERE rowid > :cursor ORDER BY rowid LIMIT 500")
    suspend fun scan(cursor: Long): List<FoodMoment>

    @Query("UPDATE food_entries SET localDate = :day WHERE id = :id")
    suspend fun relabel(id: String, day: String)

    @Query("SELECT * FROM food_entries WHERE localDate >= :start AND localDate < :end ORDER BY occurredAt, rowid")
    suspend fun range(start: String, end: String): List<FoodRow>

    @Query("SELECT * FROM food_entries ORDER BY occurredAt, rowid")
    suspend fun all(): List<FoodRow>

    @Query("SELECT COUNT(*) AS count, MIN(occurredAt) AS firstAt, MAX(occurredAt) AS lastAt FROM food_entries")
    suspend fun summary(): DiarySummary

    @Query("SELECT * FROM food_entries WHERE localDate = :day ORDER BY occurredAt, rowid")
    suspend fun day(day: String): List<FoodRow>

    @Query("SELECT DISTINCT localDate FROM food_entries")
    suspend fun days(): List<String>

    @Query("SELECT * FROM food_entries WHERE occurredAt >= :start ORDER BY occurredAt DESC, rowid DESC")
    suspend fun recent(start: Long): List<FoodRow>

    @Insert
    suspend fun insert(entries: List<FoodRow>)

    @Upsert
    suspend fun put(entries: List<FoodRow>)

    @Query("DELETE FROM food_entries WHERE id IN (:ids)")
    suspend fun remove(ids: List<String>)

    @Query("DELETE FROM food_entries")
    suspend fun clearEntries()

    @Query("SELECT content FROM daily_aggregates WHERE localDate >= :start AND localDate < :end ORDER BY localDate")
    suspend fun totals(start: String, end: String): List<String>

    @Query("DELETE FROM daily_aggregates WHERE localDate = :day")
    suspend fun deleteTotal(day: String)

    @Upsert
    suspend fun saveTotals(rows: List<FoodTotal>)

    @Query("DELETE FROM daily_aggregates")
    suspend fun clearTotals()

    @Query("SELECT * FROM entity_revisions ORDER BY kind, entityId")
    suspend fun revisions(): List<RevisionRow>

    @Query("SELECT * FROM entity_revisions WHERE kind = :kind AND entityId IN (:ids)")
    suspend fun revisionsFor(kind: String, ids: List<String>): List<RevisionRow>

    @Upsert
    suspend fun saveRevisions(rows: List<RevisionRow>)

    @Query("DELETE FROM entity_revisions")
    suspend fun clearRevisions()

    @Query("DELETE FROM entity_revisions WHERE kind = 'food'")
    suspend fun clearFoodRevisions()

    @Query("SELECT * FROM pending_effects ORDER BY entityId")
    suspend fun effects(): List<NutritionEffect>

    @Query("SELECT * FROM pending_effects WHERE entityId = :id")
    suspend fun effect(id: String): NutritionEffect?

    @Upsert
    suspend fun enqueue(rows: List<NutritionEffect>)

    @Query("DELETE FROM pending_effects WHERE entityId = :id AND effectId = :effectId")
    suspend fun acknowledge(id: String, effectId: String): Int

    @Query("DELETE FROM pending_effects")
    suspend fun clearEffects()
}

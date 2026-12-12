package app.chompass.data

import androidx.datastore.preferences.core.edit
import app.chompass.models.DailyFoodTotals
import app.chompass.models.FoodEntry
import app.chompass.models.PendingFoodAnalysisDraft
import java.io.File
import java.io.IOException
import java.time.YearMonth
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One process-wide coordinator and cache for every PreferencesStore over the same files. */
internal class FoodPersistence private constructor(root: File, json: Json) {
    val mutex = Mutex()
    val migrationMutex = Mutex()
    @Volatile var bucketsMigrated = false
    val commits = MutableStateFlow(0L)
    val entries = JsonBucketStore(
        File(root, "food"), json, FoodEntry.serializer(), { it.id }, compareBy(FoodEntry::timestamp),
    )
    val aggregates = JsonBucketStore(
        File(root, "food-aggregates"), json, DailyFoodTotals.serializer(), { it.id }, compareBy(DailyFoodTotals::date),
    )

    // Tests interrupt writes at durable boundaries. Production leaves this unset.
    internal var afterStage: ((String) -> Unit)? = null

    fun publish() { commits.value += 1 }

    companion object {
        private val instances = mutableMapOf<String, FoodPersistence>()
        @Synchronized fun get(root: File, json: Json): FoodPersistence =
            instances.getOrPut(root.canonicalPath) { FoodPersistence(root, json) }
    }
}

@Serializable
internal data class FoodWriteCommand(
    val schemaVersion: Int = 1,
    val replaceAll: Boolean = false,
    val upserts: Map<String, List<FoodEntry>> = emptyMap(),
    val removals: Map<String, Set<String>> = emptyMap(),
    val revisions: Map<String, SyncRevision> = emptyMap(),
    val draft: PendingFoodAnalysisDraft? = null,
    val clearDraft: Boolean = false,
    val resetSettings: Boolean = false,
)

/** Restore fields absent from older sync formats using the current local row. */
internal fun reattachFoodLocalFields(entry: FoodEntry, local: FoodEntry?): FoodEntry {
    if (local == null) return entry
    return entry.copy(
        imageFilename = entry.imageFilename ?: local.imageFilename,
        emoji = entry.emoji ?: local.emoji,
        photoFilenames = entry.photoFilenames.ifEmpty { local.photoFilenames },
    )
}

/** Recovery and normal reads share the write mutex. No reader starts on a partial command. */
internal suspend fun <T> PreferencesStore.withFoodRead(block: suspend () -> T): T {
    migrateBucketsToFilesIfNeeded()
    return foodPersistence.mutex.withLock {
        recoverFoodWriteLocked()
        block()
    }
}

internal fun <T> PreferencesStore.observeFood(read: suspend () -> T): Flow<T> =
    foodPersistence.commits.map { withFoodRead(read) }.distinctUntilChanged()

internal suspend fun PreferencesStore.executeFoodWriteLocked(command: FoodWriteCommand) {
    // Serializing and validating the complete command precedes the first file mutation.
    val encoded = json.encodeToString(FoodWriteCommand.serializer(), command)
    try {
        dataStore.edit {
            it[Keys.PENDING_FOOD_WRITE] = encoded
            if (command.resetSettings) it[Keys.PENDING_CHAT_RESET] = true
        }
        foodPersistence.afterStage?.invoke("prepared")
        replayFoodWriteLocked(command)
    } finally {
        // Cancellation can follow a durable write. Wake existing readers so they
        // recover the journal even when the caller never reaches a success path.
        foodPersistence.publish()
    }
}

private suspend fun PreferencesStore.recoverFoodWriteLocked() {
    val raw = dataStore.data.first()[Keys.PENDING_FOOD_WRITE] ?: return
    val command = try {
        json.decodeFromString(FoodWriteCommand.serializer(), raw).also {
            require(it.schemaVersion == 1) { "Unsupported food write schema" }
            it.upserts.keys.forEach { month -> YearMonth.parse(month) }
            it.removals.forEach { (month, ids) ->
                YearMonth.parse(month)
                ids.forEach { id -> java.util.UUID.fromString(id) }
            }
        }
    } catch (error: Exception) {
        // Retain the original command for diagnosis and recovery. Never treat it as empty.
        throw IOException("Cannot recover pending food write", error)
    }
    try {
        replayFoodWriteLocked(command)
    } finally {
        foodPersistence.publish()
    }
}

private suspend fun PreferencesStore.replayFoodWriteLocked(command: FoodWriteCommand) {
    val upserts = command.upserts.mapKeys { YearMonth.parse(it.key) }
    if (command.replaceAll) {
        foodBucketStore.replaceAll(upserts)
        foodPersistence.afterStage?.invoke("food")
        foodAggregateBucketStore.replaceAll(upserts.mapValues { aggregateFoodEntriesByDay(it.value) })
    } else {
        val removals = command.removals.mapKeys { YearMonth.parse(it.key) }
            .mapValues { (_, ids) -> ids.map { java.util.UUID.fromString(it) }.toSet() }
        // Per-month application is idempotent. Persisted commands cover the full set of months.
        for (month in upserts.keys + removals.keys) {
            foodBucketStore.applyChanges(
                upsertsByMonth = mapOf(month to upserts[month].orEmpty()),
                removalIdsByMonth = mapOf(month to removals[month].orEmpty()),
            )
            foodPersistence.afterStage?.invoke("month:$month")
        }
        foodPersistence.afterStage?.invoke("food")
        rebuildDailyAggregates(upserts.keys + removals.keys)
    }
    foodPersistence.afterStage?.invoke("aggregates")
    if (command.resetSettings) {
        waterBucketStore.clear()
        weightBucketStore.clear()
        bodyFatBucketStore.clear()
        measurementBucketStore.clear()
        compositionBucketStore.clear()
        noteBucketStore.clear()
        nicotineBucketStore.clear()
        caffeineBucketStore.clear()
        chatStore.reset()
        foodPersistence.afterStage?.invoke("chat-cleared")
    }
    // Removing the journal, recording revisions and consuming the draft share one atomic edit.
    dataStore.edit { prefs ->
        if (command.resetSettings) {
            val epoch = prefs[Keys.SYNC_EPOCH] ?: 0L
            prefs.clear()
            prefs[Keys.SYNC_EPOCH] = epoch
        }
        editRevisions(prefs) { it.putAll(command.revisions) }
        if (command.draft != null) {
            prefs[Keys.PENDING_FOOD_ANALYSIS_DRAFT] =
                json.encodeToString(PendingFoodAnalysisDraft.serializer(), command.draft)
        } else if (command.clearDraft) {
            prefs.remove(Keys.PENDING_FOOD_ANALYSIS_DRAFT)
        }
        prefs.remove(Keys.PENDING_FOOD_WRITE)
    }
    foodPersistence.afterStage?.invoke("committed")
}

package app.chompass.data

import androidx.datastore.preferences.core.edit
import app.chompass.models.BodyCompositionEntry
import app.chompass.models.BodyFatEntry
import app.chompass.models.BodyMeasurement
import app.chompass.models.CaffeineEntry
import app.chompass.models.DailyNote
import app.chompass.models.NicotineEntry
import app.chompass.models.WaterEntry
import app.chompass.models.WeightEntry
import app.chompass.models.DailyFoodTotals
import app.chompass.models.FoodEntry
import app.chompass.models.PendingFoodAnalysisDraft
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.YearMonth
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One process-wide coordinator and cache for every PreferencesStore over the same files. */
internal class FoodPersistence private constructor(val root: File, json: Json) {
    val snapshot = File(root, "diary-migration-v1.json")
    val staging = File(root, "diary-migration-v1.tmp")
    val collectionMutex = Mutex()
    val deliveryMutex = Mutex()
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

    internal val waterBucketStore by lazy {
        JsonBucketStore(
            root = File(root, "water"),
            json = json,
            serializer = WaterEntry.serializer(),
            idOf = { it.id },
            order = compareBy(WaterEntry::date),
        )
    }
    internal val noteBucketStore by lazy {
        JsonBucketStore(
            root = File(root, "notes"),
            json = json,
            serializer = DailyNote.serializer(),
            idOf = { it.id },
            order = compareBy(DailyNote::date),
        )
    }
    internal val nicotineBucketStore by lazy {
        JsonBucketStore(
            root = File(root, "nicotine"),
            json = json,
            serializer = NicotineEntry.serializer(),
            idOf = { it.id },
            order = compareBy(NicotineEntry::date),
        )
    }
    internal val caffeineBucketStore by lazy {
        JsonBucketStore(
            root = File(root, "caffeine"),
            json = json,
            serializer = CaffeineEntry.serializer(),
            idOf = { it.id },
            order = compareBy(CaffeineEntry::date),
        )
    }
    internal val weightBucketStore by lazy {
        JsonBucketStore(
            root = File(root, "weight"),
            json = json,
            serializer = WeightEntry.serializer(),
            idOf = { it.id },
            order = compareBy(WeightEntry::date),
        )
    }
    internal val bodyFatBucketStore by lazy {
        JsonBucketStore(
            root = File(root, "bodyfat"),
            json = json,
            serializer = BodyFatEntry.serializer(),
            idOf = { it.id },
            order = compareBy(BodyFatEntry::date),
        )
    }
    internal val measurementBucketStore by lazy {
        JsonBucketStore(
            root = File(root, "measure"),
            json = json,
            serializer = BodyMeasurement.serializer(),
            idOf = { it.id },
            order = compareBy(BodyMeasurement::date),
        )
    }
    internal val compositionBucketStore by lazy {
        JsonBucketStore(
            root = File(root, "composition"),
            json = json,
            serializer = BodyCompositionEntry.serializer(),
            idOf = { it.id },
            order = compareBy(BodyCompositionEntry::date),
        )
    }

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
    val operationId: String? = null,
    val nutritionAction: String? = null,
    val replaceRevisions: Boolean = false,
    val metadataOnly: Boolean = false,
    val collections: CollectionWrite? = null,
    val localRevision: Boolean = false,
    val meal: MealChange? = null,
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
    return withContext(Dispatchers.IO) {
        foodPersistence.mutex.withLock {
            recoverFoodWriteLocked()
            block()
        }
    }
}

internal fun <T> PreferencesStore.observeFood(read: suspend () -> T): Flow<T> =
    foodPersistence.commits.map { withFoodRead(read) }.distinctUntilChanged()

internal suspend fun PreferencesStore.executeFoodWriteLocked(command: FoodWriteCommand) {
    val revisions = if (command.localRevision) {
        val previous = command.revisions.toRows().groupBy { it.kind }.flatMap { (kind, rows) ->
            rows.map { it.entityId }.chunked(500).flatMap { diary.dao.revisionsFor(kind, it) }
        }.associateBy { revisionKey(it.kind, it.entityId) }
        command.revisions.mapValues { (id, rev) -> nextRevision(previous[id]?.value(), rev) }
    } else command.revisions
    val prepared = command.copy(
        schemaVersion = when {
            command.meal != null -> 3
            command.collections != null -> 2
            else -> 1
        },
        operationId = UUID.randomUUID().toString(),
        revisions = revisions,
    )
    val encoded = json.encodeToString(FoodWriteCommand.serializer(), prepared)
    try {
        dataStore.edit {
            it[Keys.PENDING_FOOD_WRITE] = encoded
            if (command.resetSettings) it[Keys.PENDING_CHAT_RESET] = true
        }
        foodPersistence.afterStage?.invoke("prepared")
        replayFoodWriteLocked(prepared)
    } finally {
        // Cancellation can follow a durable write. Wake existing readers so they
        // recover the journal even when the caller never reaches a success path.
        foodPersistence.publish()
    }
}

private suspend fun PreferencesStore.recoverFoodWriteLocked() {
    val settings = dataStore.data.first()
    val raw = settings[Keys.PENDING_FOOD_WRITE]
    if (raw == null) {
        activateDiary(settings, null)
        return
    }
    val command = try {
        json.decodeFromString(FoodWriteCommand.serializer(), raw).also {
            require(it.schemaVersion == when {
                it.meal != null -> 3
                it.collections != null -> 2
                else -> 1
            }) { "Unsupported food write schema" }
            require(it.collections == null || !it.resetSettings)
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
    activateDiary(settings, command)
    try {
        replayFoodWriteLocked(if (command.operationId == null) command.copy(operationId = raw.toByteArray().chatDigest()) else command)
    } finally {
        foodPersistence.publish()
    }
}

private suspend fun PreferencesStore.replayFoodWriteLocked(command: FoodWriteCommand) {
    val enabled = dataStore.data.first()[Keys.HEALTH_CONNECT_ENABLED] == true
    if (command.collections != null) {
        command.collections.replay(this)
        foodPersistence.afterStage?.invoke("collections-written")
    }
    val state = diary.apply(command, enabled)
    foodPersistence.afterStage?.invoke("diary-committed")
    if (command.resetSettings) {
        foodBucketStore.clear()
        foodAggregateBucketStore.clear()
        Files.deleteIfExists(foodPersistence.snapshot.toPath())
        Files.deleteIfExists(foodPersistence.staging.toPath())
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
    // The journal bridges Room to preferences and the remaining legacy stores.
    dataStore.edit { prefs ->
        if (command.resetSettings) prefs.clear()
        prefs[Keys.FOOD_IN_ROOM] = true
        if (prefs[Keys.SYNC_EPOCH] != state.epoch && state.epoch > 0) {
            prefs[Keys.SYNC_STATUS] = "local_changes"
        }
        prefs[Keys.SYNC_EPOCH] = state.epoch
        prefs.remove(Keys.PENDING_FOOD_WRITE)
    }
    foodPersistence.afterStage?.invoke("committed")
}

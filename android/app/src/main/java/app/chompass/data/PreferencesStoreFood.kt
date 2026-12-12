package app.chompass.data

import androidx.datastore.preferences.core.edit
import app.chompass.models.DailyFoodTotals
import app.chompass.models.FoodEntry
import app.chompass.models.PendingFoodAnalysisDraft
import app.chompass.models.PendingFoodInputDraft
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer

// Legacy single-blob and monthly preferences are staged before Room activation.
internal fun PreferencesStore.decodeEntryListImpl(raw: String?): List<FoodEntry> =
    LenientJsonList.decode(json, FoodEntry.serializer(), raw).itemsOrEmpty

private fun PreferencesStore.encodeEntryListImpl(entries: List<FoodEntry>): String =
        json.encodeToString(ListSerializer(FoodEntry.serializer()), entries)

internal val PreferencesStore.foodEntriesImpl: Flow<List<FoodEntry>>
    get() = observeFood { diary.all() }

internal suspend fun PreferencesStore.foodEntryByIdImpl(id: UUID): FoodEntry? =
    withFoodRead { diary.entry(id.toString()) }

internal fun PreferencesStore.foodEntriesForMonthImpl(month: YearMonth): Flow<List<FoodEntry>> =
    observeFood { diary.month(month) }

internal fun PreferencesStore.foodEntriesForMonthsImpl(months: Collection<YearMonth>): Flow<List<FoodEntry>> =
    observeFood { months.flatMap { diary.month(it) } }

internal fun PreferencesStore.dailyFoodTotalsForMonthsImpl(months: Collection<YearMonth>): Flow<List<DailyFoodTotals>> =
    observeFood { months.flatMap { diary.totals(it) } }

internal suspend fun PreferencesStore.applyFoodEntryBucketChangesImpl(
    upsertsByMonth: Map<YearMonth, List<FoodEntry>> = emptyMap(),
    removalIdsByMonth: Map<YearMonth, Set<UUID>> = emptyMap(),
    draft: PendingFoodAnalysisDraft? = null,
    clearDraft: Boolean = false,
    nutritionAction: String? = null,
    expected: PlanBaseline? = null,
) {
    if (upsertsByMonth.isEmpty() && removalIdsByMonth.isEmpty() && draft == null && !clearDraft) return
    suspend fun save() = withFoodRead {
        val now = java.time.Instant.now().toString()
        val revisions = removalIdsByMonth.values.flatten().associate {
            it.toString() to SyncRevision(now, now, "food")
        }.toMutableMap()
        upsertsByMonth.values.flatten().forEach {
            revisions[it.id.toString()] = SyncRevision(now, kind = "food")
        }
        val command = FoodWriteCommand(
            upserts = upsertsByMonth.mapKeys { it.key.toString() },
            removals = removalIdsByMonth.mapKeys { it.key.toString() }.mapValues { (_, ids) -> ids.map { it.toString() }.toSet() },
            revisions = revisions,
            draft = draft,
            clearDraft = clearDraft,
            nutritionAction = nutritionAction,
            localRevision = true,
        )
        withCoachGuardLocked(expected) { executeFoodWriteLocked(command) }
    }
    if (expected == null) save() else withCollectionLock { save() }
}

/** Full replacement captures deletion revisions before preparing the durable command. */
internal suspend fun PreferencesStore.replaceAllFoodEntriesImpl(
    entries: List<FoodEntry>,
) = withFoodRead {
    val byMonth = entries.groupBy { YearMonth.from(it.timestamp.atZone(ZoneId.systemDefault())) }
    val revisions = run {
        val before = diary.all().associateBy { it.id }
        val after = entries.associateBy { it.id }
        val now = java.time.Instant.now().toString()
        buildMap {
            before.keys.filterNot { it in after }.forEach { put(it.toString(), SyncRevision(now, now, "food")) }
            after.forEach { (id, entry) ->
                if (before[id] != entry) put(id.toString(), SyncRevision(now, kind = "food"))
            }
        }
    }
    executeFoodWriteLocked(FoodWriteCommand(
        replaceAll = true,
        upserts = byMonth.mapKeys { it.key.toString() },
        localRevision = true,
        revisions = revisions,
    ))
}

/** A completed photo transfer only updates the photo fields of an unchanged row. */
internal suspend fun PreferencesStore.updateFoodPhotoFieldsImpl(entries: List<FoodEntry>, updateRemoteRef: Boolean) = withFoodRead {
    val updates = entries.mapNotNull { transferred ->
        val saved = diary.entry(transferred.id.toString()) ?: return@mapNotNull null
        if (updateRemoteRef) {
            if (saved.imageFilename != transferred.imageFilename) return@mapNotNull null
            saved.copy(photoFilenames = transferred.photoFilenames)
        } else {
            if (saved.imageFilename != null || saved.photoFilenames != transferred.photoFilenames) return@mapNotNull null
            saved.copy(imageFilename = transferred.imageFilename)
        }
    }
    if (updates.isNotEmpty()) {
        val now = java.time.Instant.now().toString()
        executeFoodWriteLocked(FoodWriteCommand(
            upserts = updates.groupBy { YearMonth.from(it.timestamp.atZone(ZoneId.systemDefault())).toString() },
            localRevision = true,
            revisions = if (updateRemoteRef) updates.associate {
                it.id.toString() to SyncRevision(now, kind = "food")
            } else emptyMap(),
        ))
    }
}

/** Preserve local writes made after the export used to merge the remote document. */
internal suspend fun PreferencesStore.applyFoodEntriesFromSyncImpl(
    entries: List<FoodEntry>,
    revisions: Map<String, SyncRevision>,
    baseline: Map<String, SyncRevision>,
    collections: CollectionWrite?,
) = withFoodRead {
    val current = diary.all().associateBy { it.id.toString() }
    val saved = diary.revisions()
    val protectedIds = (current.keys + saved.filterValues { it.kind == "food" }.keys).filterTo(hashSetOf()) { id ->
        val revision = saved[id] ?: current[id]?.let { SyncRevision(it.timestamp.toString(), kind = "food") }
        current[id]?.planned == true || revision != baseline[id]
    }
    // Downloads can attach local files without changing wire revisions after
    // export. Merge these fields while holding the same lock as photo writes.
    val merged = entries.filterNot { it.id.toString() in protectedIds }
        .map { reattachFoodLocalFields(it, current[it.id.toString()]) }
        .associateByTo(linkedMapOf()) { it.id.toString() }
    protectedIds.forEach { id -> current[id]?.let { merged[id] = it } }
    val byMonth = merged.values.groupBy { YearMonth.from(it.timestamp.atZone(ZoneId.systemDefault())) }
    executeFoodWriteLocked(FoodWriteCommand(
        replaceAll = true,
        upserts = byMonth.mapKeys { it.key.toString() },
        collections = collections,
        revisions = revisions.filter { (key, incoming) ->
            val previous = saved[key]
            if (incoming.kind == "food") key !in protectedIds
            else previous == null || previous.updatedAt < incoming.updatedAt ||
                (previous.updatedAt == incoming.updatedAt && previous.deletedAt == null)
        },
    ))
}

    /**
     * One-time migration of the legacy single-blob `foodEntries` key into
     * monthly buckets. Idempotent: a fast no-op read once already migrated,
     * otherwise a single atomic edit. DataStore's edit() commits via atomic
     * file rename, so this can never leave a partially-migrated state on
     * disk, and it's safe to re-run from scratch if interrupted.
     */
internal suspend fun PreferencesStore.migrateFoodEntriesToBucketsIfNeededImpl() {
        if (dataStore.data.first()[Keys.FOOD_ENTRIES_MIGRATED] == true) return
        dataStore.edit { prefs ->
            if (prefs[Keys.FOOD_ENTRIES_MIGRATED] == true) return@edit
            val legacy = prefs[Keys.FOOD_ENTRIES]?.let { json.decodeFromString<List<FoodEntry>>(it) }.orEmpty()
            legacy.groupBy { YearMonth.from(it.timestamp.atZone(ZoneId.systemDefault())) }
                .forEach { (month, monthEntries) ->
                    val key = Keys.foodEntriesBucket(month)
                    val existing = prefs[key]?.let { json.decodeFromString<List<FoodEntry>>(it) }.orEmpty()
                    val merged = (existing + monthEntries).distinctBy { it.id }.sortedBy { it.timestamp }
                    prefs[key] = encodeEntryListImpl(merged)
                }
            prefs[Keys.FOOD_ENTRIES]?.let { raw ->
                preserveUnreadableRaw(prefs, Keys.FOOD_ENTRIES.name, raw, FoodEntry.serializer())
            }
            prefs.remove(Keys.FOOD_ENTRIES)
            prefs[Keys.FOOD_ENTRIES_MIGRATED] = true
        }
    }

internal val PreferencesStore.favoriteKeysImpl: Flow<Set<String>> get() = dataStore.data.map { prefs ->
        prefs[Keys.FAVORITE_KEYS]?.let {
            runCatching { json.decodeFromString(SetSerializer(String.serializer()), it) }.getOrNull()
        } ?: emptySet()
    }

internal suspend fun PreferencesStore.setFavoriteKeysImpl(keys: Set<String>) {
        dataStore.edit { it[Keys.FAVORITE_KEYS] = json.encodeToString(SetSerializer(String.serializer()), keys) }
    }

    /**
     * Ordered list of favorite FoodEntry copies — mirrors iOS UserDefaults
     * key "favoriteFoodEntries". Stored as a separate copy (not a reference
     * into [foodEntries]) so a favorite survives deletion of the original
     * log entry, AND so user-defined order is preserved across restarts.
     */
internal val PreferencesStore.favoriteFoodEntriesImpl: Flow<List<FoodEntry>>
    get() = listPref(Keys.FAVORITE_ENTRIES, FoodEntry.serializer())

internal suspend fun PreferencesStore.setFavoriteFoodEntriesImpl(entries: List<FoodEntry>) =
    setListPref(Keys.FAVORITE_ENTRIES, FoodEntry.serializer(), entries)

/**
 * Writes the ordered favorites list AND its legacy keys mirror in one
 * DataStore edit. Two separate edits left a crash window where the legacy
 * mirror diverged from the ordered list. An unreadable entries blob is
 * preserved aside before the write replaces it (same semantics as
 * [setListPref]).
 */
internal suspend fun PreferencesStore.setFavoritesAtomicImpl(entries: List<FoodEntry>) {
    dataStore.edit { prefs ->
        preserveUnreadableList(prefs, Keys.FAVORITE_ENTRIES, FoodEntry.serializer())
        prefs[Keys.FAVORITE_ENTRIES] = json.encodeToString(ListSerializer(FoodEntry.serializer()), entries)
        prefs[Keys.FAVORITE_KEYS] = json.encodeToString(SetSerializer(String.serializer()), entries.map { it.favoriteKey }.toSet())
    }
}

// -- Pending food analysis draft --------------------------------------
internal val PreferencesStore.pendingFoodAnalysisDraftImpl: Flow<PendingFoodAnalysisDraft?>
    get() = observeFood { diary.state().analysis?.let { json.decodeFromString<PendingFoodAnalysisDraft>(it) } }

internal suspend fun PreferencesStore.setPendingFoodAnalysisDraftImpl(draft: PendingFoodAnalysisDraft?) = withFoodRead {
    diary.dao.save(diary.state().copy(analysis = draft?.let { json.encodeToString(PendingFoodAnalysisDraft.serializer(), it) },
        token = UUID.randomUUID().toString()))
    foodPersistence.publish()
}

internal val PreferencesStore.pendingFoodInputDraftImpl: Flow<PendingFoodInputDraft?>
    get() = observeFood { diary.state().input?.let { json.decodeFromString<PendingFoodInputDraft>(it) } }

internal suspend fun PreferencesStore.setPendingFoodInputDraftImpl(draft: PendingFoodInputDraft?) = withFoodRead {
    diary.dao.save(diary.state().copy(input = draft?.let { json.encodeToString(PendingFoodInputDraft.serializer(), it) },
        token = UUID.randomUUID().toString()))
    foodPersistence.publish()
}

/**
 * Returns an atomic snapshot of every persisted food-image reference. A decode
 * failure returns null so cleanup never treats unreadable user data as empty.
 */
internal suspend fun PreferencesStore.foodImageReferenceFilenamesImpl(): Set<String>? = withFoodRead {
    foodImageReferencesLocked()
}

internal suspend fun PreferencesStore.foodImageReferencesLocked(): Set<String>? {
    val prefs = dataStore.data.first()
    val foods = diary.all()
    val state = diary.state()
    val favorites = prefs[Keys.FAVORITE_ENTRIES]?.let { raw ->
        runCatching {
            json.decodeFromString(ListSerializer(FoodEntry.serializer()), raw)
        }.getOrNull() ?: return null
    }.orEmpty()
    val analysisDraft = state.analysis?.let { raw ->
        runCatching { json.decodeFromString<PendingFoodAnalysisDraft>(raw) }.getOrNull()
            ?: return null
    }
    val inputDraft = state.input?.let { raw ->
        runCatching { json.decodeFromString<PendingFoodInputDraft>(raw) }.getOrNull()
            ?: return null
    }

    return buildSet {
        chatStore.database.meals().photos().forEach { add(it) }
        foods.forEach { entry -> entry.imageFilename?.let { add(it) } }
        favorites.forEach { entry -> entry.imageFilename?.let { add(it) } }
        analysisDraft?.imageFilename?.let { add(it) }
        inputDraft?.resolvedImageFilenames?.forEach { if (it.isNotBlank()) add(it) }
    }
}

// -- Food database search sources -------------------------------------
//
// Three independent switches for the Add Food search sources. Turning one off
// only removes it from the search fan-out (see FoodDatabaseSearch.enabledSources)
// — barcode lookups and already-logged entries are untouched.
//
// All three default on. The two bundled indexes are on-device SQLite, so
// searching them costs a query nothing but milliseconds. Open Food Facts is the
// one source that leaves the phone, and it ships on too (maintainer call
// 2026-09-15), so the unified search answers with the packaged products people
// type by brand; the Settings switch and the sheet's heading chip switch it
// back off. Both write this one preference, so either control moves the other
// and the choice survives the sheet, the screen and the process.
internal val PreferencesStore.foodSearchOpenFoodFactsEnabledImpl: Flow<Boolean>
    get() = dataStore.data.map { it[Keys.FOOD_SEARCH_OFF_ENABLED] ?: true }

internal suspend fun PreferencesStore.setFoodSearchOpenFoodFactsEnabledImpl(v: Boolean) {
    dataStore.edit { it[Keys.FOOD_SEARCH_OFF_ENABLED] = v }
}

internal val PreferencesStore.foodSearchUsdaEnabledImpl: Flow<Boolean>
    get() = dataStore.data.map { it[Keys.FOOD_SEARCH_USDA_ENABLED] ?: true }

internal suspend fun PreferencesStore.setFoodSearchUsdaEnabledImpl(v: Boolean) {
    dataStore.edit { it[Keys.FOOD_SEARCH_USDA_ENABLED] = v }
}

internal val PreferencesStore.foodSearchSwissEnabledImpl: Flow<Boolean>
    get() = dataStore.data.map { it[Keys.FOOD_SEARCH_SWISS_ENABLED] ?: true }

internal suspend fun PreferencesStore.setFoodSearchSwissEnabledImpl(v: Boolean) {
    dataStore.edit { it[Keys.FOOD_SEARCH_SWISS_ENABLED] = v }
}

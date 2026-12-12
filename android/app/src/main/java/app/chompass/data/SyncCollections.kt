package app.chompass.data

import app.chompass.models.FoodEntry
import app.chompass.models.GoalJournal
import app.chompass.models.GoalJournalEntry
import app.chompass.models.Recipe
import java.time.Instant
import java.time.YearMonth
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Acquire this before the diary lock. Network and Health Connect calls stay outside.
internal suspend inline fun <T> PreferencesStore.withCollectionLock(block: () -> T): T =
    foodPersistence.collectionMutex.withLock { block() }

private suspend fun PreferencesStore.commitChangesLocked(
    kind: String,
    saved: Set<UUID>,
    removed: Set<UUID>,
    write: suspend () -> Unit,
) = withContext(NonCancellable) {
    write()
    if (saved.isEmpty() && removed.isEmpty()) return@withContext
    updateSyncRevisionsImpl { revisions ->
        val now = Instant.now().toString()
        for (id in saved + removed) {
            val key = revisionKey(kind, id.toString())
            val deletion = if (id in saved) null else now
            revisions[key] = nextRevision(revisions[key], SyncRevision(now, deletion, kind))
        }
    }
}

internal suspend fun <T> PreferencesStore.changeBuckets(
    kind: String,
    upserts: Map<YearMonth, List<T>>,
    removals: Map<YearMonth, Set<UUID>>,
    idOf: (T) -> UUID,
    write: suspend () -> Unit,
) = withCollectionLock {
    val saved = upserts.values.flatten().mapTo(mutableSetOf(), idOf)
    commitChangesLocked(kind, saved, removals.values.flatten().toSet(), write)
}

internal suspend fun <T> PreferencesStore.replaceCollectionLocked(
    kind: String,
    before: List<T>,
    after: List<T>,
    idOf: (T) -> UUID?,
    write: suspend () -> Unit,
) {
    val old = before.associateBy(idOf)
    val next = after.associateBy(idOf)
    val saved = next.filter { (id, row) -> old[id] != row }.keys.filterNotNull().toSet()
    val removed = (old.keys - next.keys).filterNotNull().toSet()
    commitChangesLocked(kind, saved, removed, write)
}

internal suspend fun PreferencesStore.saveFavoritesLocked(entries: List<FoodEntry>) =
    replaceCollectionLocked("favorite", favoriteFoodEntries.first(), entries, { it.id }) {
        setFavoritesAtomicImpl(entries)
    }

internal suspend fun PreferencesStore.editRecipes(edit: (List<Recipe>) -> List<Recipe>) = withCollectionLock {
    val before = recipes.first()
    val after = edit(before)
    replaceCollectionLocked("recipe", before, after, { it.id }) { setRecipesImpl(after) }
}

internal suspend fun PreferencesStore.editGoalJournal(edit: (List<GoalJournalEntry>) -> List<GoalJournalEntry>?) =
    withCollectionLock {
        val before = goalJournal.first()
        val after = edit(before) ?: return@withCollectionLock
        replaceCollectionLocked("goal_journal", before, after, { row ->
            GoalJournal.parseDateOrNull(row.date)?.let(GoalJournal::idFor)
        }) { setGoalJournalImpl(after) }
    }

package app.chompass.data

import app.chompass.models.BodyCompositionEntry
import app.chompass.models.BodyFatEntry
import app.chompass.models.BodyMeasurement
import app.chompass.models.CaffeineEntry
import app.chompass.models.DailyNote
import app.chompass.models.FoodEntry
import app.chompass.models.GoalJournalEntry
import app.chompass.models.NicotineEntry
import app.chompass.models.Recipe
import app.chompass.models.WaterEntry
import app.chompass.models.WeightEntry
import java.time.YearMonth
import java.util.UUID
import kotlinx.serialization.Serializable

/** An empty replacement clears the collection. A missing replacement edits individual months. */
@Serializable
internal data class BucketChange<T>(
    val replacement: List<T>? = null,
    val upserts: Map<String, List<T>> = emptyMap(),
    val removals: Map<String, Set<String>> = emptyMap(),
) {
    init {
        require(replacement == null || (upserts.isEmpty() && removals.isEmpty()))
        for (month in upserts.keys + removals.keys) YearMonth.parse(month)
        for (ids in removals.values) ids.forEach { UUID.fromString(it) }
    }

    suspend fun apply(
        replace: suspend (List<T>) -> Unit,
        patch: suspend (Map<YearMonth, List<T>>, Map<YearMonth, Set<UUID>>) -> Unit,
    ) {
        if (replacement != null) {
            replace(replacement)
        } else {
            patch(
                upserts.mapKeys { YearMonth.parse(it.key) },
                removals.mapKeys { YearMonth.parse(it.key) }.mapValues { (_, ids) ->
                    ids.mapTo(mutableSetOf(), UUID::fromString)
                },
            )
        }
    }

    companion object {
        fun <T> patch(upserts: Map<YearMonth, List<T>>, removals: Map<YearMonth, Set<UUID>>) =
            BucketChange(
                upserts = upserts.mapKeys { it.key.toString() },
                removals = removals.mapKeys { it.key.toString() }.mapValues { (_, ids) ->
                    ids.mapTo(mutableSetOf()) { it.toString() }
                },
            )
    }
}

/** Replay only absolute values. Never rerun a merge, generate an ID or advance a clock here. */
@Serializable
internal data class CollectionWrite(
    val water: BucketChange<WaterEntry>? = null,
    val notes: BucketChange<DailyNote>? = null,
    val nicotine: BucketChange<NicotineEntry>? = null,
    val caffeine: BucketChange<CaffeineEntry>? = null,
    val weights: BucketChange<WeightEntry>? = null,
    val bodyFat: BucketChange<BodyFatEntry>? = null,
    val measurements: BucketChange<BodyMeasurement>? = null,
    val compositions: BucketChange<BodyCompositionEntry>? = null,
    val favorites: List<FoodEntry>? = null,
    val mirrorFavoriteKeys: Boolean = true,
    val recipes: List<Recipe>? = null,
    val goalJournal: List<GoalJournalEntry>? = null,
) {
    suspend fun replay(store: PreferencesStore) {
        water?.apply(store::setWaterEntriesImpl, store::applyWaterBucketChangesImpl)
        notes?.apply(store::setNoteEntriesImpl, store::applyNoteBucketChangesImpl)
        nicotine?.apply(store::setNicotineEntriesImpl, store::applyNicotineBucketChangesImpl)
        caffeine?.apply(store::setCaffeineEntriesImpl, store::applyCaffeineBucketChangesImpl)
        weights?.apply(store::setWeightEntriesImpl, store::applyWeightBucketChangesImpl)
        bodyFat?.apply(store::setBodyFatEntriesImpl, store::applyBodyFatBucketChangesImpl)
        measurements?.apply(store::setBodyMeasurementsImpl, store::applyMeasurementBucketChangesImpl)
        compositions?.apply(store::setBodyCompositionsImpl, store::applyCompositionBucketChangesImpl)
        if (favorites != null) {
            if (mirrorFavoriteKeys) store.setFavoritesAtomicImpl(favorites) else store.setFavoriteFoodEntriesImpl(favorites)
        }
        recipes?.let { store.setRecipesImpl(it) }
        goalJournal?.let { store.setGoalJournalImpl(it) }
    }
}

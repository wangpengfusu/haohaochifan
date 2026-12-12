package app.chompass.sync

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.edit
import app.chompass.data.KeyStore
import app.chompass.data.PreferencesStore
import app.chompass.data.SyncRevision
import app.chompass.data.WaterRepository
import app.chompass.models.FoodEntry
import app.chompass.models.FoodSource
import app.chompass.export.SyncDocument
import app.chompass.models.WaterEntry
import app.chompass.models.WeightEntry
import java.time.YearMonth
import java.time.ZoneId
import app.chompass.parity.ParityFixtures
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import java.util.UUID
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class SyncRepositoryConflictTest {
    @Test fun localWritesTrackRevisionsWithoutWebDavConfiguration() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PreferencesStore(context)
        prefs.dataStore.edit { it.clear() }
        val keys = KeyStore(context, context.getSharedPreferences("synthetic-local-sync", Context.MODE_PRIVATE))
        val repo = SyncRepository(prefs, keys, WebDavClient(), context)
        val ids = List(20) { UUID.randomUUID() }
        ids.map { id -> async { repo.touch(id, "food") } }.awaitAll()
        assertEquals(20, prefs.syncRevisions.first().size)
        repo.tombstone(ids.first(), "food")
        assertNotNull(prefs.syncRevisions.first().getValue(ids.first().toString()).deletedAt)
        assertEquals(21L, prefs.syncEpoch.first())
        assertEquals("local_changes", prefs.syncPendingReason.first())
        val earlier = mapOf(ids[1].toString() to SyncRevision("2025-01-01T00:00:00Z", "2025-01-01T00:00:00Z"))
        prefs.clearAll(earlier)
        assertEquals(20, prefs.syncRevisions.first().size)
        assertTrue(prefs.syncRevisions.first().values.all { it.deletedAt != null })
        assertTrue(prefs.syncRevisions.first().getValue(ids[1].toString()).updatedAt > "2025-01-01T00:00:00Z")
        assertEquals(22L, prefs.syncEpoch.first())
        assertEquals("local_changes", prefs.syncPendingReason.first())
    }

    @Test fun sharedBucketsIncludeEditsAndDeletionsMadeDuringImport() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PreferencesStore(context)
        prefs.clearAll()
        val keys = KeyStore(context, context.getSharedPreferences("synthetic-import", Context.MODE_PRIVATE))
        val repo = SyncRepository(prefs, keys, WebDavClient(), context)
        val other = PreferencesStore(context)
        val water = WaterRepository(other)
        val first = WaterEntry(milliliters = 120)
        val removed = WaterEntry(milliliters = 230)
        val weight = WeightEntry(weightKg = 70.0)
        val month = YearMonth.from(weight.date.atZone(ZoneId.systemDefault()))
        prefs.setWaterEntries(listOf(first, removed))
        prefs.setWeightEntries(listOf(weight))
        val old = repo.exportDocumentJson()
        val additions = List(6) { WaterEntry(milliliters = 200 + it) }
        val importing = async { repo.importDocumentJson(old) }
        val changes = additions.map { row -> async { water.add(row) } }
        water.update(first.id, 410)
        water.delete(removed.id)
        other.applyWeightBucketChanges(mapOf(month to listOf(weight.copy(weightKg = 68.5))))
        changes.awaitAll()
        importing.await()
        assertTrue(repo.importDocumentJson(old) is SyncRepository.SyncResult.Success)
        val rows = prefs.waterEntries.first().associate { it.id to it.milliliters }
        assertEquals(7, rows.size)
        assertEquals(410, rows[first.id])
        assertFalse(rows.containsKey(removed.id))
        additions.forEach { assertEquals(it.milliliters, rows[it.id]) }
        assertEquals(68.5, prefs.weightEntries.first().single().weightKg, 0.001)
        assertNotNull(prefs.syncRevisions.first().getValue("water:${removed.id}").deletedAt)

        val moved = weight.copy(date = weight.date.minusSeconds(60L * 86400), weightKg = 67.0)
        val remote = SyncDocument.buildJson(
            foodEntries = emptyList(), favorites = emptyList(), weights = listOf(moved),
            bodyFats = emptyList(), measurements = emptyList(), water = emptyList(), recipes = emptyList(),
            revisions = mapOf("weight:${weight.id}" to SyncDocument.Revision("2099-01-01T00:00:00Z", null, "weight")),
        )
        assertTrue(repo.importDocumentJson(remote) is SyncRepository.SyncResult.Success)
        assertEquals(67.0, prefs.weightEntries.first().single().weightKg, 0.001)
    }

    @Test fun interruptedImportRecoversDiaryBucketsAndClocksFromOneCommand() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PreferencesStore(context)
        prefs.clearAll()
        val keys = KeyStore(context, context.getSharedPreferences("synthetic-replay", Context.MODE_PRIVATE))
        val repo = SyncRepository(prefs, keys, WebDavClient(), context)
        val meal = FoodEntry(name = "Meal", calories = 100, protein = 5.0, carbs = 15.0, fat = 2.0, source = FoodSource.MANUAL)
        val sip = WaterEntry(milliliters = 200)
        val weight = WeightEntry(weightKg = 64.0)
        val stamp = "2099-01-01T00:00:00Z"
        val remote = SyncDocument.buildJson(
            foodEntries = listOf(meal), favorites = listOf(meal), weights = listOf(weight),
            bodyFats = emptyList(), measurements = emptyList(), water = listOf(sip), recipes = emptyList(),
            revisions = mapOf(
                meal.id.toString() to SyncDocument.Revision(stamp, null, "food"),
                "favorite:${meal.id}" to SyncDocument.Revision(stamp, null, "favorite"),
                "water:${sip.id}" to SyncDocument.Revision(stamp, null, "water"),
                "weight:${weight.id}" to SyncDocument.Revision(stamp, null, "weight"),
            ),
        )
        val epoch = prefs.syncEpoch.first()
        prefs.foodPersistence.afterStage = { if (it == "collections-written") throw java.io.IOException("exit") }
        try {
            val error = runCatching { repo.importDocumentJson(remote) }.exceptionOrNull()
            assertEquals("exit", error?.message)
        } finally {
            prefs.foodPersistence.afterStage = null
        }
        val reopened = PreferencesStore(context)
        assertEquals(weight.id, reopened.weightEntries.first().single().id)
        assertEquals(sip.id, reopened.waterEntries.first().single().id)
        assertEquals(meal.id, reopened.favoriteFoodEntries.first().single().id)
        assertEquals(meal.id, reopened.foodEntries.first().single().id)
        assertEquals(epoch + 1, reopened.syncEpoch.first())
        assertEquals(4, reopened.syncRevisions.first().values.count { it.updatedAt == stamp })
    }

    @Test fun photoTransferCannotUndoFavoriteEditsOrResurrectDeletedFavorites() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PreferencesStore(context)
        prefs.clearAll()
        val keys = KeyStore(context, context.getSharedPreferences("synthetic-photo", Context.MODE_PRIVATE))
        val repo = SyncRepository(prefs, keys, WebDavClient(), context)
        val before = List(3) {
            FoodEntry(name = "saved-$it", source = FoodSource.MANUAL, calories = 10, protein = 1.0, carbs = 1.0, fat = 0.0,
                timestamp = java.time.Instant.parse("2026-12-12T00:00:00Z"),
                photoFilenames = listOf("photos/000000000000000$it.jpg"))
        }
        prefs.setFavoritesAtomic(before)
        val renamed = before.first().copy(name = "edited")
        val changed = before[1].copy(imageFilename = "replacement.jpg")
        prefs.setFavoritesAtomic(listOf(changed, renamed))
        val clock = prefs.syncEpoch.first()
        repo.applyFavoritePhotos(before, before.map { it.copy(imageFilename = "download.jpg") }, upload = false)
        val downloaded = prefs.favoriteFoodEntries.first()
        assertEquals(listOf(changed, renamed.copy(imageFilename = "download.jpg")), downloaded)
        assertEquals(clock, prefs.syncEpoch.first())
        val newer = downloaded.last().copy(name = "new edit")
        prefs.setFavoritesAtomic(listOf(newer))
        val afterEdit = prefs.syncEpoch.first()
        val refs = listOf("photos/1111111111111111.jpg")
        repo.applyFavoritePhotos(downloaded, downloaded.map { it.copy(photoFilenames = refs) }, upload = true)
        assertEquals(listOf(newer.copy(photoFilenames = refs)), prefs.favoriteFoodEntries.first())
        assertEquals(afterEdit + 1, prefs.syncEpoch.first())
    }

    @Test fun conflictReloadsFreshValidatorsAndRemainsPendingAfterThreeAttempts() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PreferencesStore(context)
        prefs.dataStore.edit { it.clear() }
        val keys = KeyStore(context, context.getSharedPreferences("synthetic-sync", Context.MODE_PRIVATE))
        keys.setWebDavPassword("fixture")
        prefs.setWebDavUrl("https://dav.invalid/doc")
        prefs.setWebDavUsername("fixture")
        var remote = ParityFixtures.readText("sync-sample.json")
        val conditions = mutableListOf<String?>()
        var reads = 0
        var validator: String? = null
        var conflict = true
        var editDuringPut = false
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val get = request.method == "GET"
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
            if (get) {
                val tag = validator ?: "\"" + (++reads) + "\""
                response.code(200).header("ETag", tag).body(remote.toResponseBody())
            } else {
                conditions += request.header("If-Match")
                assertNull(request.header("If-None-Match"))
                if (editDuringPut) runBlocking {
                    prefs.updateSyncRevisions { it["during"] = SyncRevision("2026-12-12T00:00:00Z") }
                }
                response.code(if (conflict) 412 else 201).body("".toResponseBody())
            }.build()
        }.build()
        val repo = SyncRepository(prefs, keys, WebDavClient(http), context)
        assertTrue(repo.syncNow() is SyncRepository.SyncResult.Failed)
        assertEquals(listOf("\"1\"", "\"2\"", "\"3\""), conditions)
        assertEquals("conflict", prefs.syncPendingReason.first())
        assertNull(prefs.lastSyncAt.first())

        validator = "W/\"weak\""
        assertTrue(repo.syncNow() is SyncRepository.SyncResult.Failed)
        assertEquals(3, conditions.size)
        assertEquals("weak_or_invalid_etag", prefs.syncPendingReason.first())

        validator = "\"strong\""
        conflict = false
        editDuringPut = true
        assertTrue(repo.syncNow() is SyncRepository.SyncResult.Failed)
        assertEquals("local_changes", prefs.syncPendingReason.first())
        assertNull(prefs.lastSyncAt.first())

        editDuringPut = false
        assertTrue(repo.syncNow() is SyncRepository.SyncResult.Success)
        assertNull(prefs.syncPendingReason.first())
        assertNotNull(prefs.lastSyncAt.first())

        repo.touch(UUID.randomUUID(), "food")
        assertEquals("local_changes", prefs.syncPendingReason.first())
        remote = "invalid"
        assertTrue(repo.syncNow() is SyncRepository.SyncResult.Failed)
        assertEquals("invalid_document", prefs.syncPendingReason.first())
    }
}

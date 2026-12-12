package app.chompass.data

import android.app.Application
import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import app.chompass.models.FoodEntry
import app.chompass.models.FoodSource
import app.chompass.models.PendingFoodAnalysisDraft
import app.chompass.services.ai.FoodAnalysis
import java.io.IOException
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.YearMonth
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class FoodWriteRecoveryTest {
    private fun prefs() = PreferencesStore(RuntimeEnvironment.getApplication())
    private val january = YearMonth.of(2026, 1)
    private val february = YearMonth.of(2026, 2)

    private fun entry(month: Int = 1, id: UUID = UUID.randomUUID(), name: String = "Meal") = FoodEntry(
        id = id, name = name, calories = 120, protein = 5.0, carbs = 10.0, fat = 3.0,
        timestamp = Instant.parse("2026-${month.toString().padStart(2, '0')}-10T12:00:00Z"),
        source = FoodSource.MANUAL,
    )

    private fun draft() = PendingFoodAnalysisDraft(FoodAnalysis(
        name = "Draft", calories = 120, protein = 5.0, carbs = 10.0, fat = 3.0, servingSizeGrams = 100.0,
    ), createdAt = Instant.parse("2026-12-12T00:00:00Z"))

    @Before fun reset() = runBlocking {
        prefs().foodPersistence.afterStage = null
        prefs().clearAll()
    }

    @After fun removeFault() { prefs().foodPersistence.afterStage = null }

    private suspend fun interruptAt(stage: String, write: suspend () -> Unit) {
        prefs().foodPersistence.afterStage = { if (it == stage) throw IOException("simulated exit at $stage") }
        try {
            write()
            fail("Expected interruption at $stage")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("simulated exit"))
        } finally {
            prefs().foodPersistence.afterStage = null
        }
    }

    @Test fun crossMonthMoveRecoversAtEveryDurableBoundary() = runBlocking {
        for (stage in listOf("prepared", "month:2026-02", "month:2026-01", "food", "aggregates", "committed")) {
            prefs().clearAll()
            val before = entry()
            val after = before.copy(timestamp = entry(2).timestamp, name = "Moved")
            prefs().applyFoodEntryBucketChanges(mapOf(january to listOf(before)))
            prefs().setPendingFoodAnalysisDraft(draft())
            val epoch = prefs().syncEpoch.first()
            interruptAt(stage) {
                prefs().applyFoodEntryBucketChanges(
                    mapOf(february to listOf(after)), mapOf(january to setOf(before.id)), clearDraft = true,
                )
            }
            // Every facade read recovers before exposing files, revisions or draft state.
            val fresh = prefs()
            assertEquals(listOf(after), fresh.foodEntries.first())
            assertTrue(fresh.foodEntriesForMonth(january).first().isEmpty())
            assertEquals(listOf(120), fresh.dailyFoodTotalsForMonths(listOf(january, february)).first().map { it.calories })
            assertNull(fresh.pendingFoodAnalysisDraft.first())
            assertNull(fresh.syncRevisions.first().getValue(before.id.toString()).deletedAt)
            assertEquals(epoch + 1, fresh.syncEpoch.first())
            assertNull(fresh.dataStore.data.first()[Keys.PENDING_FOOD_WRITE])
            // Repeating reads performs no further revision or epoch update.
            fresh.foodEntries.first()
            assertEquals(epoch + 1, fresh.syncEpoch.first())
        }
    }

    @Test fun recoveryPreservesDraftAndTombstoneBeforeAcceptingNextWrite() = runBlocking {
        val old = entry()
        prefs().applyFoodEntryBucketChanges(mapOf(january to listOf(old)))
        val pending = draft()
        interruptAt("aggregates") {
            prefs().applyFoodEntryBucketChanges(removalIdsByMonth = mapOf(january to setOf(old.id)), draft = pending)
        }
        val next = entry(2)
        prefs().applyFoodEntryBucketChanges(mapOf(february to listOf(next)))
        assertEquals(listOf(next), prefs().foodEntries.first())
        assertEquals(pending, prefs().pendingFoodAnalysisDraft.first())
        assertNotNull(prefs().syncRevisions.first().getValue(old.id.toString()).deletedAt)
    }

    @Test fun concurrentPreferencesInstancesShareOneWriterAndCurrentCache() = runBlocking {
        val rows = List(20) { entry() }
        rows.map { row -> async {
            prefs().applyFoodEntryBucketChanges(mapOf(january to listOf(row)))
        } }.awaitAll()
        assertEquals(rows.map { it.id }.toSet(), prefs().foodEntries.first().map { it.id }.toSet())
        assertEquals(20, prefs().syncRevisions.first().size)
        assertEquals(2400, prefs().dailyFoodTotalsForMonths(listOf(january)).first().single().calories)
    }

    @Test fun unreadableCommandRemainsPersistedAndBlocksNewMutations() = runBlocking {
        val raw = "{unreadable"
        prefs().dataStore.edit { it[Keys.PENDING_FOOD_WRITE] = raw }
        try {
            prefs().applyFoodEntryBucketChanges(mapOf(january to listOf(entry())))
            fail("Expected corrupt journal failure")
        } catch (expected: IOException) {
            assertEquals("Cannot recover pending food write", expected.message)
        }
        assertEquals(raw, prefs().dataStore.data.first()[Keys.PENDING_FOOD_WRITE])
        prefs().dataStore.edit { it.remove(Keys.PENDING_FOOD_WRITE) }
        assertTrue(prefs().foodEntries.first().isEmpty())
    }

    @Test fun syncKeepsWritesAndDeletesMadeAfterExportAndUsesRemoteRevision() = runBlocking {
        val old = entry()
        val removed = entry(name = "To delete")
        prefs().replaceAllFoodEntries(listOf(old, removed))
        val baseline = prefs().syncRevisions.first()
        val edited = old.copy(name = "Local edit")
        val added = entry(2)
        prefs().applyFoodEntryBucketChanges(mapOf(january to listOf(edited), february to listOf(added)), mapOf(january to setOf(removed.id)))
        val remote = entry(2)
        val remoteRevision = SyncRevision("2026-12-12T00:00:00Z")
        prefs().applyFoodEntriesFromSync(
            listOf(old, removed, remote),
            baseline + (remote.id.toString() to remoteRevision),
            baseline,
        )
        assertEquals(setOf(edited, added, remote), prefs().foodEntries.first().toSet())
        assertEquals(remoteRevision, prefs().syncRevisions.first().getValue(remote.id.toString()))
        assertNotNull(prefs().syncRevisions.first().getValue(removed.id.toString()).deletedAt)
    }

    @Test fun interruptedFullReplaceAndResetAreReplayable() = runBlocking {
        val old = entry()
        val next = entry(2)
        prefs().replaceAllFoodEntries(listOf(old))
        interruptAt("food") { prefs().replaceAllFoodEntries(listOf(next)) }
        assertEquals(listOf(next), prefs().foodEntries.first())
        assertNotNull(prefs().syncRevisions.first().getValue(old.id.toString()).deletedAt)
        interruptAt("aggregates") { prefs().clearAll(emptyMap()) }
        assertTrue(prefs().foodEntries.first().isEmpty())
        assertTrue(prefs().dailyFoodTotalsForMonths(listOf(january, february)).first().isEmpty())
        assertTrue(prefs().syncRevisions.first().values.all { it.deletedAt != null })
    }

    @Test fun completedPhotoTransferPreservesConcurrentContentAndDeletedRows() = runBlocking {
        val old = entry().copy(photoFilenames = listOf("photos/a.jpg"))
        prefs().replaceAllFoodEntries(listOf(old))
        prefs().applyFoodEntryBucketChanges(mapOf(january to listOf(old.copy(name = "Edited"))))
        prefs().updateFoodPhotoFields(listOf(old.copy(imageFilename = "local.jpg")), updateRemoteRef = false)
        assertEquals("Edited", prefs().foodEntryById(old.id)?.name)
        assertEquals("local.jpg", prefs().foodEntryById(old.id)?.imageFilename)
        prefs().applyFoodEntryBucketChanges(removalIdsByMonth = mapOf(january to setOf(old.id)))
        prefs().updateFoodPhotoFields(listOf(old.copy(photoFilenames = listOf("photos/b.jpg"))), updateRemoteRef = true)
        assertNull(prefs().foodEntryById(old.id))
    }

    @Test fun syncKeepsPhotoDownloadedAfterExportWhileApplyingRemoteContent() = runBlocking {
        val old = entry().copy(photoFilenames = listOf("photos/a.jpg"), emoji = "🥣")
        prefs().replaceAllFoodEntries(listOf(old))
        val baseline = prefs().syncRevisions.first()
        prefs().updateFoodPhotoFields(listOf(old.copy(imageFilename = "downloaded.jpg")), updateRemoteRef = false)
        assertEquals(baseline, prefs().syncRevisions.first())
        val remote = old.copy(name = "Remote edit", emoji = null)
        val remoteRevision = SyncRevision("2026-12-13T00:00:00Z", kind = "food")
        prefs().applyFoodEntriesFromSync(
            listOf(remote), mapOf(old.id.toString() to remoteRevision), baseline,
        )
        assertEquals(remote.copy(imageFilename = "downloaded.jpg", emoji = "🥣"), prefs().foodEntryById(old.id))
        assertEquals(remoteRevision, prefs().syncRevisions.first().getValue(old.id.toString()))
    }

    @Test fun reopenedDataStoreAndColdBucketsRecoverEveryInterruptedStage() = runBlocking {
        for (stage in listOf("prepared", "month:2026-02", "month:2026-01", "food", "aggregates", "committed")) {
            val root = Files.createTempDirectory("food-recovery-").toFile()
            val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
                override fun getFilesDir(): File = root
            }
            var storeJob = SupervisorJob()
            fun openStore() = PreferencesStore(context, PreferenceDataStoreFactory.create(
                scope = CoroutineScope(Dispatchers.IO + storeJob),
                produceFile = { File(root, "diary.preferences_pb") },
            ))
            try {
                val before = entry()
                val after = before.copy(timestamp = entry(2).timestamp, name = "Recovered")
                val first = openStore()
                first.applyFoodEntryBucketChanges(mapOf(january to listOf(before)))
                first.setPendingFoodAnalysisDraft(draft())
                val epoch = first.syncEpoch.first()
                first.foodPersistence.afterStage = { if (it == stage) throw IOException("exit") }
                try {
                    first.applyFoodEntryBucketChanges(
                        mapOf(february to listOf(after)), mapOf(january to setOf(before.id)), clearDraft = true,
                    )
                    fail("Expected interruption")
                } catch (expected: IOException) {
                    assertEquals("exit", expected.message)
                }
                storeJob.cancelAndJoin()
                dropFoodCache(root)
                storeJob = SupervisorJob()
                val reopened = openStore()
                assertEquals(listOf(after), reopened.foodEntries.first())
                assertEquals(listOf(120), reopened.dailyFoodTotalsForMonths(listOf(january, february)).first().map { it.calories })
                assertNull(reopened.pendingFoodAnalysisDraft.first())
                assertEquals(epoch + 1, reopened.syncEpoch.first())
                assertNull(reopened.dataStore.data.first()[Keys.PENDING_FOOD_WRITE])
            } finally {
                storeJob.cancelAndJoin()
                dropFoodCache(root)
                root.deleteRecursively()
            }
        }
    }

    @Test fun existingSubscriberRecoversCancelledWriteWithoutExposingPartialMonths() = runBlocking {
        val before = entry()
        val after = before.copy(timestamp = entry(2).timestamp)
        prefs().applyFoodEntryBucketChanges(mapOf(january to listOf(before)))
        val snapshots = Channel<List<FoodEntry>>(Channel.UNLIMITED)
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            prefs().foodEntries.collect { snapshots.send(it) }
        }
        try {
            assertEquals(listOf(before), withTimeout(5_000) { snapshots.receive() })
            prefs().foodPersistence.afterStage = {
                if (it == "month:2026-02") {
                    prefs().foodPersistence.afterStage = null
                    throw CancellationException("cancelled after month write")
                }
            }
            val writer = launch {
                prefs().applyFoodEntryBucketChanges(
                    mapOf(february to listOf(after)), mapOf(january to setOf(before.id)),
                )
            }
            writer.join()
            assertTrue(writer.isCancelled)
            assertEquals(listOf(after), withTimeout(5_000) { snapshots.receive() })
            assertNull(prefs().dataStore.data.first()[Keys.PENDING_FOOD_WRITE])
            assertTrue(snapshots.tryReceive().isFailure)
        } finally {
            observer.cancelAndJoin()
        }
    }

    // Simulate loss of process-local file caches after closing the DataStore.
    // Reflection keeps the cache-reset operation outside the production API.
    private fun dropFoodCache(root: File) {
        val field = FoodPersistence::class.java.getDeclaredField("instances")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val instances = field.get(null) as MutableMap<String, FoodPersistence>
        synchronized(FoodPersistence.Companion) {
            instances.remove(File(root, "chompass-buckets").canonicalPath)
        }
    }
}

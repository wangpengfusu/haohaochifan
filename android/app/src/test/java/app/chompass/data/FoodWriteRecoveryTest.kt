package app.chompass.data

import android.app.Application
import app.chompass.ui.home.mealFromText
import app.chompass.ui.home.scale
import app.chompass.ui.home.withFood
import android.content.ContextWrapper
import androidx.room.Room
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import app.chompass.models.FoodEntry
import app.chompass.models.FoodSource
import app.chompass.models.WaterEntry
import app.chompass.models.WeightEntry
import app.chompass.models.PendingFoodAnalysisDraft
import app.chompass.models.PendingFoodInputDraft
import app.chompass.services.health.NutritionWriteGate
import app.chompass.services.FoodImageStore
import java.io.ByteArrayOutputStream
import kotlinx.serialization.encodeToString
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

    @Test fun legacyPlanAdoptionIsAtomicAndOldLogCanBeCorrectedInPlace() = runBlocking {
        val store = prefs()
        val repo = FoodRepository(store)
        val planned = entry().copy(planned = true)
        repo.addEntry(planned)
        val task = app.chompass.ui.home.legacyMeal(planned)
        val first = store.commitMeal(task, MealAction.CONFIRM, planned)
        assertEquals(planned.id.toString(), first.entryId)
        assertEquals(120, store.withFoodRead { store.diary.totals(january).single().calories })
        assertTrue(runCatching { store.commitMeal(task, MealAction.CONFIRM, planned, "late") }.isFailure)
        val undone = store.commitMeal(first, MealAction.UNDO)
        assertEquals(MealStage.PLANNED, undone.stage)
        assertTrue(store.foodEntries.first().isEmpty())
        assertNotEquals(first.entryId, store.commitMeal(undone, MealAction.CONFIRM, planned).entryId)
        val oldLog = entry().copy(calories = 620)
        repo.addEntry(oldLog)
        val edit = app.chompass.ui.home.legacyMeal(oldLog)
        val saved = store.commitMeal(edit, MealAction.CONFIRM, oldLog.copy(calories = 310))
        assertEquals(oldLog.id.toString(), saved.entryId)
        assertEquals(430, store.withFoodRead { store.diary.totals(january).single().calories })
    }

    @Test fun reviewCountsOnlyCompleteDaysAndSeparatesMissingTraining() = runBlocking {
        val store = prefs()
        val monday = java.time.LocalDate.parse("2026-01-05")
        val repo = FoodRepository(store)
        for (i in 0L..3L) {
            val day = monday.plusDays(i)
            repo.addEntry(entry().copy(calories = if (i == 3L) 900 else 500,
                timestamp = day.atTime(12,0).atZone(java.time.ZoneId.systemDefault()).toInstant()))
            if (i < 3) store.markCoverage(day, "complete")
        }
        store.commitMeal(MealTask(day = monday.plusDays(4).toString(), draft = MealDraft(name = "面")), MealAction.NOTE)
        val plan = app.chompass.models.FitnessPlan(trainingDays = listOf(1,3,5), sessionMinutes = 40,
            title = "常规", instructions = "步行")
        val version = PlanVersion(1, null, monday.toString(), "UTC", 0, "edit")
        val done = listOf(monday, monday.plusDays(4)).associate {
            it.toString() to PlanCompletion("done$it", it.toString(), 1, 0, "UTC", "manual", sessionId = "$it:1")
        }
        val history = PlanHistory(listOf(DatedPlan(version, plan)), done)
        val review = store.weeklyReview(history, monday, monday.plusDays(6))
        assertEquals(5, review.recorded)
        assertEquals(3, review.complete)
        assertEquals(2, review.partial)
        assertEquals(2, review.unknown)
        assertEquals(500, review.average)
        assertEquals(3, review.due)
        assertEquals(2, review.finished)
        val wednesday = monday.plusDays(2).toString()
        val report = TrainingFeedback("$wednesday:1", wednesday, 1, "未练", "加班", "", null, 0)
        val updated = store.weeklyReview(history.copy(feedback = mapOf(wednesday to report)), monday, monday.plusDays(6))
        assertEquals(1, updated.feedback)
        assertEquals(3, updated.due)
        assertEquals(2, updated.finished)
    }

    @Test fun menuSelectionSurvivesDescriptionAndPortionCorrectionsUntilUndo() = runBlocking {
        val store = prefs()
        val item = MenuItem("牛肉面", "", index = 1, kind = "soup", id = "item", verified = true)
        val input = MealTask(draft = MealDraft(menuMode = true, mealType = "dinner", menu = listOf(item)))
        val ranked = store.commitMeal(input, MealAction.RANK)
        assertEquals(ranked.offers, store.commitMeal(input, MealAction.RANK).offers)
        val plan = store.commitMeal(ranked, MealAction.PLAN)
        val edited = plan.copy(draft = plan.draft.copy(name = "牛肉面（小份）", identity = ""))
        assertTrue(runCatching { store.commitMeal(edited, MealAction.NOTE) }.exceptionOrNull() is MenuProblem)
        val note = store.commitMeal(edited.copy(draft = edited.draft.copy(identity = "same")), MealAction.NOTE)
        assertTrue(note.ateRecommendation(null))
        val logged = store.commitMeal(note, MealAction.CONFIRM, entry())
        val half = store.mealFromText("刚才那份吃了一半").single()
        assertEquals(logged.selectedOffer, half.draft.pick)
        assertTrue(half.ateRecommendation(store.foodEntries.first().single()))
        val undone = store.commitMeal(logged, MealAction.UNDO)
        assertFalse(undone.ateRecommendation(null))
        val replacement = undone.draft.copy(name = "牛肉面", identity = "changed", pick = null)
        assertFalse(store.commitMeal(undone.copy(draft = replacement), MealAction.NOTE).ateRecommendation(null))
    }

    @Test fun diaryScopesOpenTasksButCorrectionsFollowTheActualFoodDay() = runBlocking {
        val store = prefs()
        val meals = store.chatStore.database.meals()
        val food = entry()
        FoodRepository(store).addEntry(food)
        val day = food.timestamp.atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val yesterday = day.minusDays(1).toString()
        val draft = MealTask(day = day.toString())
        val note = MealTask(day = yesterday, stage = MealStage.NOTE)
        val eaten = MealTask(day = yesterday, stage = MealStage.EATEN, entryId = food.id.toString())
        for (task in listOf(draft, note, eaten)) meals.put(task.row())
        assertEquals(setOf(draft.id, eaten.id), meals.visible(day.toString()).first().map { it.id }.toSet())
        assertEquals(note.id, meals.visible(yesterday).first().single().id)
        assertEquals(setOf(draft.id, note.id), meals.visible(null).first().map { it.id }.toSet())
        assertEquals(eaten.id, store.mealFromText("刚才那份吃了一半", day.plusDays(90)).single().id)
        assertTrue(store.mealFromText("刚才那份吃了一半", day.plusDays(91)).isEmpty())
    }

    @Test fun diaryImportRespectsEditsAndDeletionsBeforeWritingPhotos() = runBlocking {
        val store = prefs()
        val repo = FoodRepository(store)
        val food = entry()
        assertEquals(1, repo.importEntries(listOf(food, food)))
        val eaten = MealTask(stage = MealStage.EATEN, entryId = food.id.toString(),
            draft = MealDraft(name = food.name), confirmedName = food.name)
        val dao = store.chatStore.database.meals()
        dao.put(eaten.row())
        assertEquals(0, repo.importEntries(listOf(food.copy(name = "stale"))) { error("duplicate photo") })
        assertEquals(food.name, store.foodEntries.first().single().name)
        repo.deleteEntry(food)
        assertTrue(dao.get(eaten.id) == null)
        assertEquals(0, repo.importEntries(listOf(food)) { error("deleted photo") })
        val images = FoodImageStore(RuntimeEnvironment.getApplication())
        dao.put(eaten.row())
        val snapshot = FoodArchive.create(store, images)
        assertTrue(snapshot.entries.isEmpty() && snapshot.tasks.isEmpty() && snapshot.images.isEmpty())
    }

    @Test fun olderTaskJsonStillRoundTripsAcrossNewOptionalFields() = runBlocking {
        val store = prefs()
        val legacy = store.commitMeal(MealTask(draft = MealDraft(name = "旧菜单")), MealAction.SAVE).row()
        val row = legacy.copy(content = legacy.content.replace(",\"offers\":[],\"selectedOffer\":null,\"confirmedName\":null", ""))
        assertNotEquals(legacy.content, row.content)
        store.chatStore.database.meals().put(row)
        val images = FoodImageStore(RuntimeEnvironment.getApplication())
        val bytes = ByteArrayOutputStream()
        FoodArchive.create(store, images).write(bytes, images)
        assertEquals(legacy.task(), FoodArchive.read(bytes.toByteArray().inputStream()).tasks.single().task())
    }

    @Test fun plannedMealsAreExcludedAndConfirmationCanBeReplayedOrUndone() = runBlocking {
        val store = prefs()
        val repo = FoodRepository(store)
        val lunch = entry().copy(calories = 1040)
        repo.addEntry(lunch)
        repo.addEntry(entry().copy(calories = 580, planned = true))
        val date = lunch.timestamp.atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        fun input() = MealTask(day = date.toString(), draft = MealDraft(name = "豆腐饭", time = "19:10", kcal = "580"))
        val plan = store.commitMeal(input(), MealAction.PLAN)
        assertEquals(1040, store.withFoodRead { store.diary.totals(january).single().calories })
        val food = entry().copy(calories = 490)
        val edited = plan.copy(draft = plan.draft.copy(kcal = "490"))
        interruptAt("diary-committed") { store.commitMeal(edited, MealAction.CONFIRM, food) }
        val logged = store.commitMeal(edited, MealAction.CONFIRM, food)
        assertEquals(1530, store.withFoodRead { store.diary.totals(january).single().calories })
        assertTrue(runCatching { store.commitMeal(edited, MealAction.CONFIRM, food, "second-tab") }.exceptionOrNull() is MealConflict)
        val undone = store.commitMeal(logged, MealAction.UNDO)
        assertEquals("580", undone.draft.kcal)
        assertEquals(1040, store.withFoodRead { store.diary.totals(january).single().calories })
        val again = store.commitMeal(undone, MealAction.CONFIRM, food)
        assertNotEquals(logged.entryId, again.entryId)
        assertEquals(again, store.commitMeal(edited, MealAction.CONFIRM, food))
        assertEquals(1530, store.withFoodRead { store.diary.totals(january).single().calories })
    }

    @Test fun compoundInputCanSaveOnlyYesterdayAndUnknownNutritionRoundTrips() = runBlocking {
        val store = prefs()
        val draft = store.mealFromText("帮我记一下，昨晚吃了牛肉面。以后点面都别放香菜。").single()
        assertEquals(java.time.LocalDate.now().minusDays(1).toString(), draft.day)
        assertEquals("点面时不加香菜", draft.draft.preference)
        val note = store.commitMeal(draft.copy(draft = draft.draft.copy(preference = null)), MealAction.NOTE)
        assertTrue(store.foodEntries.first().isEmpty())
        assertTrue(CoachMemoryRepository(store).current().records.isEmpty())
        val images = FoodImageStore(RuntimeEnvironment.getApplication())
        val buffer = ByteArrayOutputStream()
        FoodArchive.create(store, images).write(buffer, images)
        val restored = FoodArchive.read(buffer.toByteArray().inputStream())
        assertEquals(note, restored.tasks.single().task())
        val stale = store.commitMeal(note, MealAction.SAVE)
        store.restoreDiary(restored.preview(store), buffer.toByteArray().inputStream(), images)
        assertTrue(runCatching { store.commitMeal(stale, MealAction.CONFIRM, entry()) }.exceptionOrNull() is MealConflict)
        val current = requireNotNull(store.chatStore.database.meals().get(note.id)).task()
        store.commitMeal(current, MealAction.CONFIRM, entry())
        assertEquals(1, store.foodEntries.first().size)
        assertFalse(store.chatStore.database.meals().hasNote(note.day))
    }

    @Test fun ricePortionIsIndependentOfTheMainDish() {
        val base = entry().copy(calories = 580, constituents = listOf(
            app.chompass.models.FoodConstituent("豆腐", 400, 22.0, 34.0, 20.0, 300.0),
            app.chompass.models.FoodConstituent("米饭", 180, 4.0, 40.0, 0.0, 150.0)))
        val draft = MealDraft().withFood(base)
        assertEquals("490", draft.scale(1, 0.5).scale(1, 0.5).kcal)
        assertEquals("290", draft.scale(null, 0.5).kcal)
        assertEquals("580", draft.scale(1, 0.5).scale(1, 1.0).kcal)
        assertNull(moneyMinor("26元起"))
        assertEquals(2600, moneyMinor("26.00"))
    }

    @Test fun bucketMoveReplayKeepsOneRevisionEvenIfRoomAlreadyCommitted() = runBlocking {
        for (stage in listOf("prepared", "collections-written", "diary-transaction", "diary-committed", "committed")) {
            val store = prefs()
            store.clearAll()
            val row = WaterEntry(date = entry().timestamp, milliliters = 200)
            val moved = row.copy(date = entry(2).timestamp, milliliters = 300)
            store.setWaterEntries(listOf(row))
            val key = "water:${row.id}"
            store.updateSyncRevisions { it[key] = SyncRevision("2099-01-01T00:00:00Z", kind = "water") }
            val epoch = store.syncEpoch.first()
            interruptAt(stage) {
                store.applyWaterBucketChanges(mapOf(february to listOf(moved)), mapOf(january to setOf(row.id)))
            }
            val reopened = prefs()
            assertEquals(listOf(moved), reopened.waterEntries.first())
            assertEquals(epoch + 1, reopened.syncEpoch.first())
            assertEquals("2099-01-01T00:00:00.001Z", reopened.syncRevisions.first().getValue(key).updatedAt)
            assertNull(reopened.dataStore.data.first()[Keys.PENDING_FOOD_WRITE])
            interruptAt(stage) { reopened.setWaterEntries(emptyList()) }
            assertTrue(store.waterEntries.first().isEmpty())
            assertNotNull(store.syncRevisions.first().getValue(key).deletedAt)
        }
    }

    @Test fun onlyOneCoachWriteMayConsumeTheSameDependencies() = runBlocking {
        val store = prefs()
        val initial = store.coachBaseline()
        val writeMeal = async { runCatching {
            FoodRepository(store).addEntry(entry(), writeHealth = false, expected = initial)
        } }
        val writeWater = async { runCatching {
            WaterRepository(prefs()).add(WaterEntry(milliliters = 250), initial)
        } }
        val results = listOf(writeMeal.await(), writeWater.await())
        assertEquals(1, results.count { it.isSuccess })
        assertEquals(1, results.count { it.exceptionOrNull() is PlanConflict })
        assertEquals(1, store.foodEntries.first().size + store.waterEntries.first().size)

        val current = store.coachBaseline()
        store.setUntrackedDays(setOf("2026-01-01"))
        val weights = WeightRepository(store, ProfileRepository(store))
        val stale = runCatching { weights.addEntry(WeightEntry(weightKg = 70.0), current) }
        assertTrue(stale.exceptionOrNull() is PlanConflict)
        assertTrue(store.weightEntries.first().isEmpty())
        weights.addEntry(WeightEntry(weightKg = 70.0), store.coachBaseline())
        assertEquals(70.0, store.weightEntries.first().single().weightKg, 0.001)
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

    @Test fun reopenedDataStoreAndRoomRecoverEveryInterruptedStage() = runBlocking {
        for (stage in listOf("prepared", "month:2026-02", "month:2026-01", "food", "aggregates",
            "diary-transaction", "diary-committed", "committed")) {
            val root = Files.createTempDirectory("food-recovery-").toFile()
            val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
                override fun getFilesDir(): File = root
            }
            fun openDatabase() = Room.databaseBuilder(context, ChatDatabase::class.java, File(root, "food.db").path).build()
            var database = openDatabase()
            var storeJob = SupervisorJob()
            fun openStore() = PreferencesStore(context, PreferenceDataStoreFactory.create(
                scope = CoroutineScope(Dispatchers.IO + storeJob),
                produceFile = { File(root, "diary.preferences_pb") },
            ), ChatStore(database, File(root, "chat.json")))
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
                database.close()
                dropFoodCache(root)
                database = openDatabase()
                storeJob = SupervisorJob()
                val reopened = openStore()
                assertEquals(listOf(after), reopened.foodEntries.first())
                assertEquals(listOf(120), reopened.dailyFoodTotalsForMonths(listOf(january, february)).first().map { it.calories })
                assertNull(reopened.pendingFoodAnalysisDraft.first())
                assertEquals(epoch + 1, reopened.syncEpoch.first())
                assertNull(reopened.dataStore.data.first()[Keys.PENDING_FOOD_WRITE])
            } finally {
                storeJob.cancelAndJoin()
                database.close()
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
    @Test fun monthlyMigrationPreservesDraftsRevisionsAndPendingUpdatesAcrossInterruptions() = runBlocking {
        val app: Application = RuntimeEnvironment.getApplication()
        val key = UUID.randomUUID().toString()
        val row = entry().copy(imageFilename = "meal.jpg", iron = 7.0, emoji = "🍜")
        val input = PendingFoodInputDraft(imageFilenames = listOf("one.jpg", "two.jpg"),
            createdAt = Instant.parse("2026-12-12T00:00:00Z"))
        val revision = SyncRevision("2026-01-10T00:00:00Z")
        val saved = mapOf(row.id.toString() to revision)
        val db = Room.databaseBuilder(app, ChatDatabase::class.java, key).build()
        val dir = File(app.filesDir, key).apply { mkdirs() }
        val context = object : ContextWrapper(app) { override fun getFilesDir() = dir }
        val job = SupervisorJob()
        val store = PreferencesStore(context, PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + job), produceFile = { File(dir, "legacy.preferences_pb") },
        ), ChatStore(db, File(dir, "chat.json")))
        try {
            store.foodBucketStore.replaceAll(mapOf(january to listOf(row)))
            store.dataStore.edit {
                it[Keys.SYNC_REVISIONS] = store.json.encodeToString(saved)
                it[Keys.SYNC_EPOCH] = 9L
                it[Keys.PENDING_FOOD_INPUT_DRAFT] = store.json.encodeToString(input)
                it[Keys.PENDING_FOOD_ANALYSIS_DRAFT] = store.json.encodeToString(draft())
                it[Keys.PENDING_NUTRITION_HEALTH_WRITES] = row.id.toString()
            }
            val file = File(dir, "chompass-buckets/food/$january.json")
            val original = file.readBytes()
            file.writeText("[broken]")
            assertTrue(runCatching { store.foodEntries.first() }.isFailure)
            assertNull(store.diary.dao.state())
            assertEquals("[broken]", file.readText())
            file.writeBytes(original)
            for (stage in listOf("diary-backup", "diary-month", "diary-verified", "diary-activated")) {
                store.foodPersistence.afterStage = { if (it == stage) throw IOException(stage) }
                assertEquals(stage, runCatching { store.foodEntries.first() }.exceptionOrNull()?.message)
                assertNotNull(store.rawSnapshot()[Keys.SYNC_REVISIONS])
                if (stage != "diary-activated") assertNull(store.diary.dao.state())
            }
            store.foodPersistence.afterStage = null
            assertEquals(listOf(row), store.foodEntries.first())
            assertEquals(saved, store.syncRevisions.first())
            assertEquals(9L, store.syncEpoch.first())
            assertEquals(input, store.pendingFoodInputDraft.first())
            assertEquals(draft(), store.pendingFoodAnalysisDraft.first())
            assertEquals("update", store.diary.dao.effects().single().action)
            assertNull(store.rawSnapshot()[Keys.SYNC_REVISIONS])
            store.replaceAllFoodEntries(emptyList())
            assertArrayEquals(original, file.readBytes())
            assertEquals("delete", store.diary.dao.effects().single().action)
            store.clearAll()
            assertFalse(file.exists())
            assertFalse(store.foodPersistence.snapshot.exists())
        } finally {
            job.cancelAndJoin()
            db.close()
        }
    }

    @Test fun interruptedDeferredDeliveryAndLateAcknowledgmentCannotDropANewerAction() = runBlocking {
        val store = prefs()
        store.setHealthConnectEnabled(true)
        val row = entry()
        val edited = row.copy(calories = 480)
        val id = row.id.toString()
        interruptAt("diary-committed") {
            store.applyFoodEntryBucketChangesImpl(mapOf(january to listOf(row)), nutritionAction = "write")
        }
        assertEquals(row, store.foodEntryById(row.id))
        assertEquals("write", store.diary.dao.effect(id)?.action)
        val calls = mutableListOf<String>()
        var canDelete = false
        val adapter = object : NutritionHealthSync {
            override suspend fun writeGate() = NutritionWriteGate.ALLOWED
            override suspend fun write(entry: FoodEntry): Boolean = error("Retry must reconcile by client ID")
            override suspend fun update(entry: FoodEntry): Boolean {
                calls += "update:${entry.calories}"
                if (entry == row) {
                    store.applyFoodEntryBucketChangesImpl(mapOf(january to listOf(edited)), nutritionAction = "update")
                } else {
                    store.applyFoodEntryBucketChanges(removalIdsByMonth = mapOf(january to setOf(row.id)))
                }
                return true
            }
            override suspend fun delete(entryId: UUID): Boolean {
                calls += "delete"
                return canDelete
            }
        }
        val worker = NutritionHealthRetry(store.nutritionOutbox, adapter)
        worker.retryPending()
        assertEquals("update", store.diary.dao.effect(id)?.action)
        worker.retryPending()
        assertEquals("delete", store.diary.dao.effect(id)?.action)
        assertNull(store.foodEntryById(row.id))
        canDelete = true
        List(3) { async { NutritionHealthRetry(prefs().nutritionOutbox, adapter).retryPending() } }.awaitAll()
        assertEquals(listOf("update:120", "update:480", "delete", "delete"), calls)
        assertTrue(store.diary.dao.effects().isEmpty())
    }

    @Test fun futureRevisionAndSameIdFavoriteSurviveLocalMutation() = runBlocking {
        val store = prefs()
        val row = entry()
        val id = row.id.toString()
        val future = SyncRevision("2099-01-01T00:00:00Z")
        val favorite = future.copy(kind = "favorite")
        store.updateSyncRevisions {
            it[id] = future
            it[revisionKey("favorite", id)] = favorite
        }
        store.applyFoodEntryBucketChanges(mapOf(january to listOf(row)))
        val saved = store.syncRevisions.first()
        assertTrue(Instant.parse(saved.getValue(id).updatedAt) > Instant.parse(future.updatedAt))
        assertEquals(favorite, saved[revisionKey("favorite", id)])

        store.clearAll(emptyMap())
        val removed = store.syncRevisions.first()
        for ((key, previous) in saved) {
            val tombstone = removed.getValue(key)
            assertTrue(Instant.parse(tombstone.updatedAt) > Instant.parse(previous.updatedAt))
            assertEquals(tombstone.updatedAt, tombstone.deletedAt)
        }
    }

    @Test fun diaryArchiveRestoresNewWritesWithPhotosAfterConflictAndRollback() = runBlocking {
        val store = prefs()
        val images = FoodImageStore(RuntimeEnvironment.getApplication())
        val meal = entry().copy(imageFilename = "meal.jpg", sodium = 18.0)
        val photo = ByteArray(180000) { (it % 193).toByte() }
        images.file("meal.jpg").writeBytes(photo)
        store.setHealthConnectEnabled(true)
        store.applyFoodEntryBucketChangesImpl(mapOf(january to listOf(meal)), draft = draft(), nutritionAction = "write")
        val original = FoodArchive.create(store, images)
        val bytes = ByteArrayOutputStream().also { original.write(it, images) }.toByteArray()
        val decoded = FoodArchive.read(bytes.inputStream())
        assertEquals(original, decoded)
        assertTrue(runCatching { FoodArchive.read(bytes.copyOf(bytes.size / 2).inputStream()) }.isFailure)
        val outdated = decoded.preview(store)
        store.replaceAllFoodEntries(emptyList())
        images.file("meal.jpg").writeText("newer")
        assertTrue(runCatching { store.restoreDiary(outdated, bytes.inputStream(), images) }
            .exceptionOrNull() is DiaryChanged)
        val preview = decoded.preview(store)
        interruptAt("diary-restored") { store.restoreDiary(preview, bytes.inputStream(), images) }
        assertTrue(store.foodEntries.first().isEmpty())
        assertEquals("delete", store.diary.dao.effects().single().action)
        store.restoreDiary(preview, bytes.inputStream(), images)
        val restored = store.foodEntries.first().single()
        assertEquals(meal, restored.copy(imageFilename = meal.imageFilename))
        assertEquals("newer", images.file("meal.jpg").readText())
        assertArrayEquals(photo, images.file(requireNotNull(restored.imageFilename)).readBytes())
        assertEquals(draft(), store.pendingFoodAnalysisDraft.first())
        assertEquals(original.effects, store.diary.dao.effects())
        assertEquals(original.revisions, store.syncRevisions.first())
        assertEquals(120, store.dailyFoodTotalsForMonths(listOf(january)).first().single().calories)
        assertTrue(runCatching { store.restoreDiary(preview, bytes.inputStream(), images) }.isFailure)
    }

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

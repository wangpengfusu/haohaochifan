package app.chompass.data

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import app.chompass.models.ChatMessage
import app.chompass.models.CoachGuide
import app.chompass.models.FitnessPlan
import app.chompass.models.PlanNutrition
import app.chompass.models.UserProfile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject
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
class PlanMigrationTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val name = "plans-${UUID.randomUUID()}"
    private lateinit var job: kotlinx.coroutines.CompletableJob
    private lateinit var prefs: PreferencesStore
    private lateinit var store: ChatStore
    private val plans get() = prefs.plans
    private val chat get() = ChatRepository(prefs)
    private val draft = FitnessPlan(listOf(1, 5), 30, title = "训练", instructions = "走路",
        nutrition = PlanNutrition(2000, 120, 245, 60, "三餐"))
    private val profile = UserProfile(weightKg = 62.0)
    private val date = "2026-11-20"

    @Before fun open() {
        job = SupervisorJob()
        val dir = File(app.filesDir, name).apply { mkdirs() }
        store = ChatStore(Room.databaseBuilder(app, ChatDatabase::class.java, name).build(), File(dir, "chat.json"))
        prefs = PreferencesStore(app, PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + job),
            produceFile = { File(dir, "prefs.preferences_pb") },
        ), store)
    }

    @After fun close() = runBlocking {
        job.cancelAndJoin()
        store.database.close()
    }

    private suspend fun interrupted(at: String, block: suspend () -> Unit) {
        store.afterStage = { if (it == at) throw IOException(it) }
        try {
            block()
            fail("Missed $at")
        } catch (e: IOException) {
            assertEquals(at, e.message)
        } finally {
            store.afterStage = null
        }
    }

    @Test fun coachDraftExpiresOnDiaryChangeAndRefreshUsesNewBaseline() = runBlocking {
        val initial = prefs.coachBaseline()
        prefs.storeCoachPlanDraft(draft, initial)
        val preview = requireNotNull(prefs.planPreview.first())
        assertFalse(preview.needsReview)
        prefs.markCoverage(java.time.LocalDate.now(), "fasted")
        assertTrue(requireNotNull(prefs.planPreview.first()).needsReview)
        assertTrue(runCatching { prefs.confirmCoachPlan(draft, draft, preview.id) }.exceptionOrNull() is PlanConflict)
        prefs.storeCoachPlanDraft(draft, refresh = preview)
        val current = requireNotNull(prefs.planPreview.first())
        assertFalse(current.needsReview)
        prefs.confirmCoachPlan(draft, draft, current.id)
        assertEquals(draft.copy(nutrition = draft.nutrition?.copy(effectiveFrom = LocalDate.now().toString())), prefs.fitnessPlan.first())
    }

    @Test fun unreadableMemoryDoesNotCrashPlanPreviewOrOverwriteDraft() = runBlocking {
        prefs.storeCoachPlanDraft(draft, prefs.coachBaseline())
        val key = androidx.datastore.preferences.core.stringPreferencesKey("coach_memory_v1")
        prefs.dataStore.edit { it[key] = "{" }
        assertNull(prefs.planPreview.first())
        assertEquals(draft, prefs.coachPlanDraft.first())
        prefs.dataStore.edit { it.remove(key) }
        assertEquals(draft, prefs.planPreview.first()?.plan)
    }

    @Test fun upgradesTheExportedV1SchemaWithExistingChatRows() = runBlocking {
        val file = File("schemas/app.chompass.data.ChatDatabase/1.json")
        val schema = JSONObject(file.readText()).getJSONObject("database")
        val id = UUID.randomUUID()
        app.openOrCreateDatabase(name, 0, null).use { db ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                fun create(item: JSONObject) {
                    db.execSQL(item.getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")))
                }
                create(entity)
                val indices = entity.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) create(indices.getJSONObject(j))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL("INSERT INTO chat_messages VALUES ('$id','luli',1,'user','old',10,0,'',NULL)")
            db.execSQL("INSERT INTO chat_migration_state VALUES ('luli',1,'','',1,1,'old',1)")
            db.version = 1
        }
        prefs.dataStore.edit { it[Keys.CHAT_IN_ROOM] = true }
        prefs.completeWelcome(draft)
        assertEquals(draft, prefs.fitnessPlan.first())
        assertEquals("old", chat.getById(id)?.content)
    }

    @Test fun resumesAfterEachBoundaryPreservingSourceReceiptDraftAndLegacyCheckins() = runBlocking {
        val receipt = PlanReceipt("old", "old-input", 7)
        prefs.dataStore.edit {
            it[Keys.USER_PROFILE] = Json.encodeToString(profile)
            it[Keys.FITNESS_PLAN] = Json.encodeToString(draft)
            it[Keys.PLAN_REVISION] = 7
            it[Keys.PROFILE_REVISION] = 9
            it[Keys.PLAN_RECEIPTS] = Json.encodeToString(listOf(receipt))
            it[Keys.COACH_PLAN_DRAFT] = Json.encodeToString(draft)
            it[Keys.ONBOARDING_COMPLETED] = true
            it[Keys.COACH_GUIDE] = Json.encodeToString(CoachGuide(weightKg = 62.0))
            it[Keys.FITNESS_COMPLETED_DATES] = setOf(date)
        }
        for (at in listOf("plan-snapshot", "plan-verified", "plan-activated")) {
            interrupted(at) { plans.export() }
            assertTrue(prefs.rawSnapshot().hasPlanSource())
            assertEquals(at == "plan-activated", plans.dao.state() != null)
            close()
            open()
        }
        assertEquals(7L, prefs.planBaseline().planRevision)
        assertEquals(9L, prefs.planBaseline().profileRevision)
        assertTrue(prefs.readColdStartPrefs().onboarded)
        assertEquals(profile, prefs.userProfile.first())
        assertEquals(CoachGuide(weightKg = 62.0), prefs.coachGuide.first())
        assertTrue(requireNotNull(prefs.planPreview.first()).needsReview)
        assertFalse(prefs.rawSnapshot().hasPlanSource())
        val archive = plans.export().snapshot
        assertEquals(listOf(receipt), archive.receipts)
        assertEquals(1, archive.versions.size)
        assertNull(archive.completions.single().zone)
        assertEquals(setOf(date), prefs.fitnessCompletedDates.first())
        prefs.setFitnessCompleted(date, false)
        List(12) { async(Dispatchers.IO) { prefs.setFitnessCompleted(date, true) } }.awaitAll()
        assertEquals(2, plans.dao.completions().size)
        assertEquals(1, plans.dao.completions().count { it.revokedAt == null })
    }

    @Test fun staleOrDamagedSourceCannotBeOverwritten() = runBlocking {
        prefs.dataStore.edit { it[Keys.USER_PROFILE] = "invalid json" }
        assertTrue(runCatching { prefs.setUserProfile(profile) }.isFailure)
        assertEquals("invalid json", prefs.rawSnapshot()[Keys.USER_PROFILE])
        assertNull(plans.dao.state())
        prefs.dataStore.edit { it[Keys.USER_PROFILE] = Json.encodeToString(profile) }
        interrupted("plan-activated") { plans.export() }
        prefs.dataStore.edit { it[Keys.PROFILE_REVISION] = 5 }
        assertTrue(runCatching { prefs.setUserProfile(profile) }.isFailure)
        assertTrue(prefs.rawSnapshot().hasPlanSource())
        prefs.dataStore.edit { it.remove(Keys.PROFILE_REVISION) }
        assertEquals(profile, prefs.userProfile.first())
    }

    @Test fun messageDraftConfirmationAndReceiptRollbackTogether() = runBlocking {
        prefs.setUserProfile(profile)
        val baseline = prefs.planBaseline()
        val input = ChatMessage(role = ChatMessage.Role.USER, content = "训练")
        val answer = ChatMessage(role = ChatMessage.Role.ASSISTANT, content = "走路")
        val confirmation = answer.copy(id = UUID.randomUUID(), content = "已确认")
        chat.append(input)
        val turn = chat.turn(input.id, "")
        interrupted("plan-chat") { chat.appendReply(turn, answer, draft, baseline) }
        close()
        open()
        assertNull(prefs.planPreview.first())
        assertNull(chat.getById(answer.id))
        chat.appendReply(turn, answer, draft, baseline)
        val id = requireNotNull(prefs.planPreview.first()?.id)
        interrupted("plan-chat") { prefs.confirmCoachPlan(draft, draft, id, confirmation) }
        close()
        open()
        assertEquals(profile, prefs.userProfile.first())
        assertEquals(id, prefs.planPreview.first()?.id)
        assertNull(plans.dao.receipt(id))
        assertTrue(plans.dao.versions().isEmpty())
        assertNull(chat.getById(confirmation.id))
        val calls = List(8) { async(Dispatchers.IO) {
            prefs.confirmCoachPlan(draft, draft, id, confirmation.copy(id = UUID.randomUUID()))
        } }.awaitAll()
        assertEquals(1, calls.distinct().size)
        assertEquals(1, plans.dao.versions().size)
        assertEquals(3, chat.messages.first().size)
        assertEquals(2000, prefs.userProfile.first()?.customCalories)
        assertNull(prefs.coachPlanDraft.first())
        assertEquals(CoachGuide.Stage.DONE, prefs.coachGuide.first().stage)
    }

    @Test fun shorterSessionDoesNotExpireHotelWeekOrChangeLongTermPlan() = runBlocking {
        val today = LocalDate.now()
        val start = today.plusDays(8L - today.dayOfWeek.value)
        prefs.completeWelcome(draft)
        prefs.adoptWelcome(prefs.planHistory.first())
        prefs.updateFitnessPlan(draft, listOf(2,4), 20, "出差", "酒店徒手",
            start.plusDays(6), prefs.planHistory.first().token, start)
        val before = prefs.planHistory.first()
        val day = start.plusDays(1)
        assertNull(before.training(start).current)
        val id = requireNotNull(before.training(day).current).id
        prefs.updateFitnessPlan(draft, listOf(2), 15, "短版", "3/9/3", day, before.token, day, id)
        prefs.updateFitnessPlan(draft, listOf(1), 30, "长期", "骑车")
        val history = prefs.planHistory.first()
        assertEquals(15, history.on(day)?.sessionMinutes)
        assertEquals(id, history.training(day).current?.replacesSessionId)
        assertEquals(20, history.training(day.plusDays(2)).current?.prescribedContent?.sessionMinutes)
        assertEquals(30, history.on(start.plusDays(7))?.sessionMinutes)
        plans.export().snapshot.validate(prefs.json)
    }

    @Config(qualifiers = "zh-rCN")
    @Test fun weeklyReviewEditsCheckInAndFeedbackTogether() = runBlocking {
        val today = LocalDate.now()
        val date = today.toString()
        val monday = today.minusDays(today.dayOfWeek.value - 1L)
        prefs.setFitnessPlan(draft.copy(trainingDays = listOf(today.dayOfWeek.value)))
        val before = prefs.planHistory.first()
        prefs.recordFeedback(before, today, "", "", "合适", 40, completed = true)
        val done = prefs.planHistory.first()
        assertEquals(done.training(today).current?.id, done.completed.getValue(date).sessionId)
        assertEquals(1, prefs.weeklyReview(done, monday, today).finished)
        val older = done.copy(completed = mapOf(date to done.completed.getValue(date).copy(sessionId = null)))
        assertEquals("完成", older.reviewSessions(monday, today).single().status)
        assertTrue(runCatching { prefs.recordFeedback(before, today, "未练", "", "", null, false) }
            .exceptionOrNull() is PlanConflict)
        assertTrue(runCatching { prefs.recordFeedback(done, today, "部分完成", "", "", 1441, false) }.isFailure)
        assertEquals(done, prefs.planHistory.first())
        prefs.recordFeedback(done, today, "部分完成", "", "太累", 15, completed = false)
        val partial = prefs.planHistory.first()
        assertTrue(partial.completed.isEmpty())
        val review = prefs.weeklyReview(partial, monday, today)
        assertEquals(0, review.finished)
        assertEquals(1, review.outcomes["部分完成"])
        val sessions = partial.reviewSessions(monday, today)
        val note = trainingNote(app.resources, sessions, currentWeek = true, recoveryToday = false)
        assertTrue(note.message.contains("有点累"))
        assertTrue(note.title.contains("15 分钟"))
        val entry = sessions.single()
        val noTime = entry.copy(status = "完成", feedback = null)
        assertEquals("这周练了 2 天", trainingNote(app.resources, listOf(entry, noTime), true, false).title)
        assertEquals("那周练了 1 天，共 15 分钟", trainingNote(app.resources, sessions, false, false).title)
        assertEquals("这周练了 1 天，共 15 分钟",
            trainingNote(app.resources, listOf(entry, entry.copy(status = "主动休息")), true, false).title)
        prefs.recordFeedback(partial, today, "", "", "", null, completed = true)
        val restored = prefs.planHistory.first()
        assertEquals("", restored.feedback.getValue(date).outcome)
        assertEquals(1, restored.completed.size)
        plans.export().snapshot.validate(prefs.json)
    }

    @Test fun feedbackDoesNotMarkCompletedAndIsArchived() = runBlocking {
        val today = LocalDate.now()
        prefs.setFitnessPlan(draft.copy(trainingDays = listOf(today.dayOfWeek.value)))
        val before = prefs.planHistory.first()
        prefs.recordFeedback(before, today, "未练", "加班", "", null)
        val history = prefs.planHistory.first()
        assertTrue(history.completed.isEmpty())
        assertEquals("加班", history.feedback.getValue(today.toString()).reason)
        assertTrue(runCatching { prefs.recordFeedback(before, today, "主动休息", "", "", null) }
            .exceptionOrNull() is PlanConflict)
        val archive = plans.export()
        archive.snapshot.validate(prefs.json)
        assertEquals(1, archive.snapshot.feedback.size)
        prefs.setFitnessCompleted(today.toString(), true, history.token)
        assertEquals("", prefs.planHistory.first().feedback.getValue(today.toString()).outcome)
    }

    @Test fun temporaryScheduleExpiresToTheLatestBaselineAndCheckinsKeepTheirVersion() = runBlocking {
        val today = LocalDate.now()
        prefs.completeWelcome(draft)
        val history = prefs.planHistory.first()
        assertNull(history.on(today.minusDays(1)))
        prefs.updateFitnessPlan(draft, listOf(today.dayOfWeek.value), 15, "临时训练", "慢走",
            today.plusDays(2), history.token)
        assertTrue(runCatching {
            prefs.updateFitnessPlan(draft, listOf(1), 30, "冲突", "走路", today, history.token)
        }.exceptionOrNull() is PlanConflict)
        prefs.setFitnessCompleted(today.toString(), true)
        prefs.updateFitnessPlan(draft, listOf(2), 40, "长期", "骑车")
        val edited = prefs.planHistory.first()
        assertEquals(15, edited.on(today.plusDays(2))?.sessionMinutes)
        assertEquals(40, edited.on(today.plusDays(3))?.sessionMinutes)
        assertEquals(draft.nutrition, edited.on(today)?.nutrition)
        val latest = requireNotNull(prefs.fitnessPlan.first())
        prefs.updateFitnessPlan(latest, listOf(1), 20, "另一安排", "游泳", today)
        val replaced = prefs.planHistory.first()
        assertEquals(15, replaced.on(today, preserveCompletion = true)?.sessionMinutes)
        assertEquals(20, replaced.on(today)?.sessionMinutes)
        assertEquals(40, replaced.on(today.plusDays(1))?.sessionMinutes)
        val archive = plans.export()
        archive.snapshot.validate(prefs.json)
        assertEquals(4L, archive.snapshot.state.planRevision)
    }

    @Test fun rejectsUnsafeDraftsAndEditedTargetsBeforeAnyPlanOrReceiptWrite() = runBlocking {
        fun target(kcal: Int) = draft.copy(nutrition = PlanNutrition(kcal, 0, kcal / 4, 0, "test"))
        for (kcal in listOf(100, 1199, 6001)) {
            assertTrue(runCatching { prefs.storeCoachPlanDraft(target(kcal)) }.isFailure)
        }
        for (kcal in listOf(1200, 6000)) prefs.storeCoachPlanDraft(target(kcal))
        prefs.completeWelcome(draft)
        prefs.setUserProfile(profile)
        assertTrue(runCatching { prefs.storeCoachPlanDraft(target(1200)) }.isFailure)
        assertTrue(runCatching { prefs.storeCoachPlanDraft(target(6000)) }.isFailure)
        prefs.storeCoachPlanDraft(draft)
        val id = requireNotNull(prefs.planPreview.first()?.id)
        val before = prefs.planBaseline()
        for (through in listOf(null, LocalDate.now())) {
            for (kcal in listOf(100, 1200, 6000)) {
                assertTrue(runCatching { prefs.confirmCoachPlan(draft, target(kcal), id, nutritionThrough = through) }.isFailure)
            }
        }
        assertEquals(before, prefs.planBaseline())
        assertEquals(draft, prefs.coachPlanDraft.first())
        assertNull(plans.dao.receipt(id))
    }

    @Test fun temporaryNutritionHasItsOwnExpiryAndDoesNotReplaceTrainingOrProfile() = runBlocking {
        val today = LocalDate.now()
        prefs.completeWelcome(draft)
        prefs.setUserProfile(profile)
        prefs.updateFitnessPlan(draft, listOf(today.dayOfWeek.value), 15, "短时", "步行", today.plusDays(3))
        val meal = draft.copy(nutrition = PlanNutrition(1800, 120, 195, 60, "出差"))
        prefs.storeCoachPlanDraft(meal, prefs.coachBaseline())
        val id = requireNotNull(prefs.planPreview.first()?.id)
        val end = today.plusDays(1)
        val receipt = prefs.confirmCoachPlan(meal, meal, id, nutritionThrough = end)
        assertEquals(receipt, prefs.confirmCoachPlan(meal, meal, id, nutritionThrough = end))
        assertTrue(runCatching { prefs.confirmCoachPlan(meal, meal, id) }.exceptionOrNull() is PlanConflict)
        assertEquals(profile, prefs.userProfile.first())
        assertEquals(draft, prefs.fitnessPlan.first())
        prefs.setFitnessCompleted(today.toString(), true)
        val latest = draft.copy(nutrition = PlanNutrition(2200, 120, 295, 60, "长期"))
        prefs.setFitnessPlan(latest)
        val history = prefs.planHistory.first()
        assertEquals(15, history.on(today, preserveCompletion = true)?.sessionMinutes)
        assertEquals(15, history.on(end)?.sessionMinutes)
        assertEquals(1800, history.on(end)?.nutrition?.calories)
        assertEquals(2200, history.on(end.plusDays(1))?.nutrition?.calories)
        plans.export().snapshot.validate(prefs.json)
    }

    @Test fun archiveRoundTripDetectsCorruptionAndInterveningChanges() = runBlocking {
        prefs.completeWelcome(draft)
        prefs.setUserProfile(profile)
        prefs.setFitnessCompleted(date, true)
        prefs.storeCoachPlanDraft(draft)
        val before = prefs.planBaseline()
        val original = plans.export()
        val bytes = ByteArrayOutputStream().also { original.writeTo(it) }.toByteArray()
        val decoded = bytes.inputStream().use { PlanArchive.readFrom(it, prefs.json) }
        assertEquals(original, decoded)
        val invalid = String(bytes).replace("走路", "invalid").byteInputStream()
        assertTrue(runCatching { invalid.use { PlanArchive.readFrom(it, prefs.json) } }.isFailure)
        val preview = plans.preview(decoded)
        prefs.setFitnessCompleted(date, false)
        assertTrue(runCatching { plans.restore(preview) }.exceptionOrNull() is PlanConflict)
        prefs.setFitnessPlan(null)
        val retry = plans.preview(decoded)
        interrupted("plan-restored") { plans.restore(retry) }
        assertNull(prefs.fitnessPlan.first())
        plans.restore(retry)
        assertEquals(draft, prefs.fitnessPlan.first())
        assertEquals(setOf(date), prefs.fitnessCompletedDates.first())
        assertTrue(requireNotNull(prefs.planPreview.first()).needsReview)
        assertTrue(runCatching { prefs.storeCoachPlanDraft(draft, before) }.isFailure)
        assertTrue(runCatching { plans.restore(retry) }.isFailure)
        chat.clearWithDraft()
        assertNull(prefs.coachPlanDraft.first())
        prefs.clearAll()
        assertNull(prefs.userProfile.first())
        assertFalse(prefs.readColdStartPrefs().onboarded)
        assertTrue(plans.dao.versions().isEmpty())
        assertTrue(plans.dao.completions().isEmpty())
        assertFalse(store.planSnapshot.exists())
    }
}

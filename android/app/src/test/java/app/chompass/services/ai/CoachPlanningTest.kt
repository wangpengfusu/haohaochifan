package app.chompass.services.ai

import android.app.Application
import app.chompass.data.*
import app.chompass.models.*
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class CoachPlanningTest {
    private fun prefs() = PreferencesStore(RuntimeEnvironment.getApplication())

    @Test fun toolDraftIsEditableAndOnlyConfirmationChangesThePlan() = runBlocking {
        val prefs = prefs()
        prefs.dataStore.edit { it.clear() }
        val previous = FitnessPlan(listOf(1), 20)
        prefs.setFitnessPlan(previous)
        prefs.setAiFeaturesEnabled(true)
        val args = """{"title":"慢慢开始","instructions":"热身5分钟\n深蹲2组，每组8次，组间休息60秒\n散步10分钟\n放松5分钟，忙时做一组。","trainingDays":[2,5],"sessionMinutes":30}"""
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            val body = JSONObject(buffer.readUtf8())
            assertTrue(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("最后给用户出的计划要尽可能完整和有人味"))
            val message = if (calls++ == 0) JSONObject("""{"role":"assistant","tool_calls":[{"id":"p","type":"function","function":{"name":"propose_fitness_plan","arguments":""}}]}""").apply {
                getJSONArray("tool_calls").getJSONObject(0).getJSONObject("function").put("arguments",args)
            } else JSONObject("""{"role":"assistant","content":"先看看，哪里不合适就改。"}""")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"choices":[{"message":$message,"finish_reason":"stop"}]}""".toResponseBody()).build()
        }.build()
        val result = ChatService(prefs, foodAnalysisService = FoodAnalysisService(prefs=prefs,keyLookup={"test"}),
            keyLookup={"test"},preparedClient=client).sendMessage(history=emptyList(),newUserMessage="帮我制定计划",
            profile=null, weights=emptyList(),bodyFats=emptyList(),foods=emptyList(),heightMetric=true,weightMetric=true)
        val draft = requireNotNull(result.proposedPlan)
        assertEquals(previous,prefs.fitnessPlan.first())
        prefs.storeCoachPlanDraft(draft)
        assertEquals(draft, prefs().coachPlanDraft.first())
        val edit = draft.copy(trainingDays=listOf(1,4),instructions=draft.instructions+"\n第二周适应后每组多做一次。")
        prefs.confirmCoachPlan(draft,edit)
        assertEquals(edit,prefs().fitnessPlan.first())
        assertNull(prefs.coachPlanDraft.first())
        assertTrue(runCatching { prefs.confirmCoachPlan(draft,draft) }.isFailure)
        assertEquals(edit,prefs.fitnessPlan.first())
    }

    @Test fun confirmedPartialDetailsMergeAndInvalidProposalIsRejected() = runBlocking {
        val prefs = prefs()
        prefs.dataStore.edit { it.clear() }
        prefs.confirmCoachDetails(readProfileProposal(JSONObject("""{"weightKg":62.5}""")))
        prefs.confirmCoachDetails(readProfileProposal(JSONObject("""{"heightCm":168,"fatPercent":23}""")))
        val details=prefs().coachGuide.first()
        assertEquals(62.5,details.weightKg!!,0.01)
        assertEquals(168.0,details.heightCm!!,0.01)
        assertNull(prefs.userProfile.first())
        assertTrue(runCatching { readProfileProposal(JSONObject("""{"weightKg":-2}""")) }.isFailure)
        prefs.setUserProfile(UserProfile(heightCm=175.0,weightKg=70.0))
        prefs.confirmCoachDetails(details)
        assertEquals(62.5,prefs.userProfile.first()!!.weightKg,0.01)
        assertEquals(0.23,prefs.userProfile.first()!!.bodyFatPercentage!!,0.001)
    }
    @Test fun combinedPlanUpdatesBothScreensWithoutInventingAProfileAndRevisionsReplaceTargets() = runBlocking {
        val prefs = prefs()
        prefs.dataStore.edit { it.clear() }
        val nutrition = PlanNutrition(2000, 120, 245, 60, "早餐鸡蛋和燕麦，午晚餐各一份主食、蛋白质和蔬菜。")
        val draft = FitnessPlan(listOf(2, 5), 30, title = "开始的一周", instructions = "散步和徒手训练", nutrition = nutrition)
        prefs.storeCoachPlanDraft(draft)
        assertNull(prefs.fitnessPlan.first())
        prefs.confirmCoachPlan(draft, draft)
        assertNull(prefs.userProfile.first())
        val saved = prefs().fitnessPlan.first()!!
        val flow = kotlinx.coroutines.flow.MutableStateFlow(app.chompass.ui.home.HomeUiState())
        flow.value = flow.value.copy(coachPlan = saved)
        val state = flow.value
        assertEquals(nutrition.targets(), state.resolvedDayTargets.targets)
        assertEquals(2000, state.heroCalorieGoal)
        assertEquals(0, state.copy(date = java.time.LocalDate.now().minusDays(1)).baseCalorieGoal)
        val revision = draft.copy(title = "调整后", trainingDays = listOf(1, 4, 6), sessionMinutes = 40,
            nutrition = nutrition.copy(calories = 2200, proteinG = 140, carbsG = 275))
        prefs.storeCoachPlanDraft(revision)
        assertEquals(2000, prefs.fitnessPlan.first()!!.nutrition!!.calories)
        assertTrue(runCatching { prefs.confirmCoachPlan(draft, draft) }.isFailure)
        prefs.confirmCoachPlan(revision, revision)
        assertEquals(2200, app.chompass.ui.home.HomeUiState(coachPlan = prefs().fitnessPlan.first()).baseCalorieGoal)
        assertEquals(listOf(1,4,6), prefs.fitnessPlan.first()!!.trainingDays)
        val trainingOnly = revision.copy(nutrition = null, sessionMinutes = 25)
        prefs.storeCoachPlanDraft(trainingOnly)
        prefs.confirmCoachPlan(trainingOnly, trainingOnly)
        assertEquals(2200, prefs.fitnessPlan.first()!!.nutrition!!.calories)
        assertEquals(25, prefs.fitnessPlan.first()!!.sessionMinutes)
    }

    @Test fun confirmationReplacesPreviousProfileTargetModesAtomically() = runBlocking {
        val prefs = prefs()
        prefs.dataStore.edit { it.clear() }
        val old = UserProfile(weightKg = 70.0, customCalories = 3000, proteinGramsPerKg = 3.0,
            proteinTargetMode = ProteinTargetMode.G_PER_KG_TOTAL,
            macroPlan = MacroPlan(enabled = true, profiles = listOf(MacroDayProfile("old", "旧目标", 3000, 210, 350, 84)), defaultProfileId = "old"))
        prefs.setUserProfile(old)
        val draft = readFitnessProposal(JSONObject("""{"title":"新计划","instructions":"轻松运动","trainingDays":[1,4],"sessionMinutes":30,"nutrition":{"calories":2000,"proteinG":120,"carbsG":245,"fatG":60,"guidance":"三餐搭配"}}"""))
        prefs.storeCoachPlanDraft(draft)
        val bad = draft.copy(nutrition = draft.nutrition!!.copy(calories = 3000))
        assertTrue(runCatching { prefs.confirmCoachPlan(draft, bad) }.isFailure)
        assertEquals(old, prefs.userProfile.first())
        assertNull(prefs.fitnessPlan.first())
        prefs.confirmCoachPlan(draft, draft)
        val profile = prefs.userProfile.first()!!
        assertEquals(2000, profile.effectiveCalories)
        assertEquals(120, profile.effectiveProtein)
        assertEquals(245, profile.effectiveCarbs)
        assertEquals(60, profile.effectiveFat)
        assertFalse(profile.macroPlan!!.enabled)
        val state = app.chompass.ui.home.HomeUiState(profile = profile, coachPlan = prefs.fitnessPlan.first())
        assertEquals(draft.nutrition!!.targets(), state.resolvedDayTargets.targets)
        assertTrue(isPlanConfirmation("确认计划。"))
        assertFalse(isPlanConfirmation("不确认计划"))
        assertFalse(isPlanConfirmation("确认计划之前再调整一下"))
    }

    @Test fun pauseAndResumeRemainReviewableProposals() {
        val args = JSONObject("""{"title":"保持节奏","instructions":"散步和拉伸","trainingDays":[2,5],"sessionMinutes":30,"paused":true}""")
        assertTrue(readFitnessProposal(args).paused)
        args.put("paused",false)
        assertFalse(readFitnessProposal(args).paused)
        args.put("paused","true")
        assertTrue(runCatching { readFitnessProposal(args) }.isFailure)
    }


    @Test fun planRevisionGuardsEditsAndRetries() = runBlocking {
        val prefs = prefs()
        prefs.dataStore.edit { it.clear() }
        val draft = FitnessPlan(listOf(1), 30, title = "计划", instructions = "步行")
        val before = prefs.planBaseline()
        prefs.storeCoachPlanDraft(draft)
        prefs.setFitnessPlan(draft.copy(sessionMinutes = 40))
        assertTrue(runCatching { prefs.confirmCoachPlan(draft, draft) }.exceptionOrNull() is PlanConflict)
        assertTrue(runCatching { prefs.storeCoachPlanDraft(draft, before) }.isFailure)
        assertEquals(40, prefs.fitnessPlan.first()?.sessionMinutes)
        prefs.storeCoachPlanDraft(draft)
        prefs.setUserProfile(UserProfile(weightKg = 70.0))
        assertTrue(requireNotNull(prefs.planPreview.first()).needsReview)
        assertTrue(runCatching { prefs.confirmCoachPlan(draft, draft) }.isFailure)
        prefs.dataStore.edit { it.remove(Keys.PLAN_PROPOSAL) }
        val legacy = requireNotNull(prefs.planPreview.first())
        assertTrue(legacy.needsReview)
        assertTrue(runCatching { prefs.confirmCoachPlan(draft, draft) }.isFailure)
        prefs.storeCoachPlanDraft(draft, refresh = legacy)
        val id = requireNotNull(prefs.planPreview.first()?.id)
        val receipts = List(2) { async { prefs.confirmCoachPlan(draft, draft, id) } }.awaitAll()
        assertEquals(receipts.first(), receipts.last())
        assertEquals(2L, receipts.first().planRevision)
        assertTrue(runCatching { prefs.confirmCoachPlan(draft, draft.copy(title = "另一份"), id) }.isFailure)
        assertNull(prefs.coachPlanDraft.first())
    }

    @Test fun concurrentRevisionPatchesAndWipePreserveDeletes() = runBlocking {
        val prefs = prefs()
        prefs.dataStore.edit { it.clear() }
        List(20) { index -> async {
            prefs.updateSyncRevisions { it[index.toString()] = SyncRevision("2026-12-11T00:00:00Z") }
        } }.awaitAll()
        assertEquals(20, prefs.syncRevisions.first().size)
        prefs.clearAll(emptyMap())
        assertEquals(20, prefs.syncRevisions.first().values.count { it.deletedAt != null })
    }
}

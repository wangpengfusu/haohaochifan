package app.chompass.services.ai

import android.app.Application
import app.chompass.data.*
import app.chompass.models.*
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
}

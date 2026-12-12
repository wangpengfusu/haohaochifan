package app.chompass.services.ai

import android.app.Application
import app.chompass.data.PreferencesStore
import app.chompass.data.coachBaseline
import app.chompass.data.coachDiagnostics
import app.chompass.models.CoachMemoryCommand
import app.chompass.models.CoachMemoryState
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
@Config(sdk=[33], application=Application::class)
class CoachMemoryContextTest {
    @Test fun noProfileStillChatsWithConfirmedMemoryAndNoFabricatedTargets() = runBlocking {
        val prefs=PreferencesStore(RuntimeEnvironment.getApplication())
        prefs.setAiFeaturesEnabled(true)
        var body=""
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val buffer=okio.Buffer();chain.request().body!!.writeTo(buffer);body=buffer.readUtf8()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"choices":[{"message":{"role":"assistant","content":"hello"},"finish_reason":"stop"}]}""".toResponseBody()).build()
        }.build()
        val memory=CoachMemoryState().apply(CoachMemoryCommand("a",0,"save",key="food",value="No coriander"),1000)
        val context = prefs.coachContext("上周", "test-turn", emptyList(), prefs.coachBaseline(), listOf("a"))
        var checks=0
        val result=ChatService(prefs,foodAnalysisService=FoodAnalysisService(prefs= prefs,keyLookup={"fake"}),keyLookup={"fake"},preparedClient=client).sendMessage(
            history=emptyList(),newUserMessage="Dinner?",profile=null,weights=emptyList(),bodyFats=emptyList(),foods=emptyList(),heightMetric=true,weightMetric=true,
            context=context, memoryData=context.prompt + memory.prompt(1500),assertMemoryContext={ checks++ },
        )
        assertEquals("hello",result.reply)
        val prompt=JSONObject(body).getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(prompt.contains("No coriander"));assertTrue(prompt.contains("has not provided a profile"));assertFalse(prompt.contains("2000 kcal"))
        assertTrue(checks>=3)
        val manifest = prefs.chatStore.database.evidence().manifests().last()
        assertEquals("weeklyReview", JSONObject(manifest.content).getString("taskId"))
        assertFalse(manifest.content.contains("No coriander"))
        assertFalse(manifest.content.contains("Dinner?"))
        val diagnostics = prefs.coachDiagnostics()
        assertTrue(diagnostics.contains(manifest.requestId))
        assertFalse(diagnostics.contains("memory:a"))
        assertFalse(diagnostics.contains("dependencyRefs"))
        assertTrue(prompt.contains("unknownScheduleDays"))
        assertFalse(JSONObject(body).getBoolean("enable_thinking"))
    }
    @Test fun changedMemoryRejectsReturnedReply() = runBlocking {
        val prefs=PreferencesStore(RuntimeEnvironment.getApplication());prefs.setAiFeaturesEnabled(true)
        var changed=false
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            changed=true
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"choices":[{"message":{"content":"old"},"finish_reason":"stop"}]}""".toResponseBody()).build()
        }.build()
        val failure=runCatching {
            ChatService(prefs,foodAnalysisService=FoodAnalysisService(prefs=prefs,keyLookup={"fake"}),keyLookup={"fake"},preparedClient=client).sendMessage(
                history=emptyList(),newUserMessage="Dinner?",profile=null,weights=emptyList(),bodyFats=emptyList(),foods=emptyList(),heightMetric=true,weightMetric=true,
                assertMemoryContext={check(!changed)},
            )
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
    }
}

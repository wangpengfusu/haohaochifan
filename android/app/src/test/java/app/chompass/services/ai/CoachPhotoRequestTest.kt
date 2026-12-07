package app.chompass.services.ai

import android.app.Application
import app.chompass.data.PreferencesStore
import androidx.datastore.preferences.core.edit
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
class CoachPhotoRequestTest {
    @Test fun imageAndCaptionReachBailianAndProduceVisibleReply() = runBlocking {
        val prefs = PreferencesStore(RuntimeEnvironment.getApplication())
        prefs.dataStore.edit { it.clear() }
        prefs.setAiFeaturesEnabled(true)
        for (caption in listOf("请看看这张图片。", "这杯饮料适合我吗？")) {
            var received = false
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val buffer = okio.Buffer(); chain.request().body!!.writeTo(buffer)
                val request = JSONObject(buffer.readUtf8())
                val messages = request.getJSONArray("messages")
                val parts = messages.getJSONObject(messages.length()-1).getJSONArray("content")
                assertEquals(caption, parts.getJSONObject(0).getString("text"))
                assertEquals("data:image/jpeg;base64,AQID", parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
                received = true
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("""{"choices":[{"message":{"role":"assistant","content":"我看到这杯饮料了。"},"finish_reason":"stop"}]}""".toResponseBody()).build()
            }.build()
            val result = ChatService(prefs, foodAnalysisService=FoodAnalysisService(prefs=prefs,keyLookup={"test"}),
                keyLookup={"test"}, preparedClient=client).sendMessage(history=emptyList(),newUserMessage=caption,
                profile=null,weights=emptyList(),bodyFats=emptyList(),foods=emptyList(),heightMetric=true,weightMetric=true,
                imageBytes=byteArrayOf(1,2,3))
            assertTrue(received)
            assertEquals("我看到这杯饮料了。", result.reply)
        }
    }
}

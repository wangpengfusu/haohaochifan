package app.chompass.services.ai

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chompass.R
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN")
class ApiKeyConnectionTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun validKeyAcceptsResponseBeyondOldFiveSecondDeadline() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse()
                .setHeadersDelay(6, TimeUnit.SECONDS)
                .setBody("""{"data":[{"id":"qwen3.7-plus"}]}"""))
            server.start()
            val models = OpenAiModelsClient.listModelsWithMeta(
                server.url("/compatible-mode/v1").toString(), "test-key", true, OkHttpClient(),
            )
            assertEquals(listOf("qwen3.7-plus"), models.map { it.id })
            val request = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("/compatible-mode/v1/models", request.path)
            assertEquals("Bearer test-key", request.getHeader("Authorization"))
        }
    }

    @Test
    fun rejectedKeyKeepsHttpStatusInsteadOfNetworkError() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(401)
                .setBody("""{"error":{"message":"Invalid API key"}}"""))
            server.start()
            val error = runCatching {
                OpenAiModelsClient.listModelsWithMeta(server.url("/v1").toString(), "test-key", true, OkHttpClient())
            }.exceptionOrNull()
            assertTrue(error is AiError.Api)
            assertEquals(401, (error as AiError.Api).httpStatus)
            assertTrue(apiKeyTestFailureMessage(context, error).contains("HTTP 401"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun networkFailuresKeepTheirCategoryWithoutExposingRawData() {
        val cases = listOf(
            UnknownHostException("secret") to R.string.ai_key_test_dns,
            SocketTimeoutException("secret") to R.string.ai_key_test_timeout,
            SSLHandshakeException("secret") to R.string.ai_key_test_tls,
            ConnectException("secret") to R.string.ai_key_test_connect,
        )
        for ((cause, resource) in cases) {
            val result = apiKeyTestFailureMessage(context, AiError.Network(IOException(cause)))
            assertEquals(context.getString(resource), result)
            assertFalse(result.contains("secret"))
        }
        val generic = apiKeyTestFailureMessage(context, AiError.Network(IOException("secret")))
        assertTrue(generic.contains("IOException"))
        assertFalse(generic.contains("secret"))
    }
}

package app.chompass.services.ai

import app.chompass.models.Bailian
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer

/**
 * Exercise the fixed Bailian channel without changing preferences to an unsupported
 * provider or accessing the network. Only the transport redirects to loopback;
 * the app must first construct the real HTTPS Bailian request. The directory entry
 * uses the existing bundled-cloud trust path, so JVM tests need no AndroidCAStore.
 * Production TLS and endpoint policy are unchanged.
 */
internal class BailianMockTransport(server: MockWebServer, base: OkHttpClient = OkHttpClient()) {
    val directory = ProviderDirectory(
        version = 1,
        source = "test fixture",
        fetchedAt = "2026-12-07T00:00:00Z",
        entries = listOf(
            ProviderDirectoryEntry("alibaba-cn", "Bailian", Bailian.BASE_URL, "https://bailian.console.aliyun.com/"),
        ),
    )

    val client: OkHttpClient = base.newBuilder().addInterceptor { chain ->
        val request = chain.request()
        val endpoint = Bailian.BASE_URL.toHttpUrl()
        check(request.url.scheme == endpoint.scheme && request.url.host == endpoint.host &&
            request.url.port == endpoint.port && request.url.encodedPath.startsWith(endpoint.encodedPath + "/")) {
            "Unexpected AI endpoint in fixed-channel test: ${request.url}"
        }
        val local = server.url(request.url.encodedPath).newBuilder()
            .encodedQuery(request.url.encodedQuery).build()
        chain.proceed(request.newBuilder().url(local).build())
    }.build()
}

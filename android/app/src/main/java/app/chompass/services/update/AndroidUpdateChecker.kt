package app.chompass.services.update

import android.content.Context
import app.chompass.services.ai.FoodAnalysisService
import app.chompass.services.ai.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Check stable 好好吃饭 releases. GitHub excludes prereleases from the latest
 * release endpoint. The installed version is compared locally.
 */
object AndroidUpdateChecker {
    const val RELEASE_PACKAGE_NAME = "app.chompass"
    const val RELEASES_URL = "https://github.com/wangpengfusu/haohaochifan/releases"

    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/wangpengfusu/haohaochifan/releases/latest"

    /** Short budget: the check rides the app start and must never hold it. */
    private val client: OkHttpClient by lazy {
        FoodAnalysisService.defaultClient.newBuilder()
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    fun currentVersion(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0)
            .versionName
            ?.substringBefore("-")
            ?.ifBlank { null }
            ?: "Unknown"

    suspend fun check(context: Context, current: String): AndroidUpdateState {
        val latest = fetchLatestVersion() ?: return AndroidUpdateState.Failed(current)
        return if (isNewer(latest, current)) {
            AndroidUpdateState.Available(current = current, latest = latest)
        } else {
            AndroidUpdateState.UpToDate(current = current, latest = latest)
        }
    }

    private suspend fun fetchLatestVersion(): String? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(LATEST_RELEASE_API).build()
            client.newCall(request).await()
        }.map { response ->
            response.use { body ->
                if (!body.isSuccessful) {
                    null
                } else {
                    body.body?.string()?.let(::parseLatestVersion)
                }
            }
        }.getOrNull()
    }

    /** `"v5.1.0"` inside GitHub's release JSON, or null when the tag is unusable. */
    internal fun parseLatestVersion(body: String): String? =
        runCatching { JSONObject(body).optString("tag_name") }.getOrNull()
            ?.trim()
            ?.trimStart('v', 'V')
            ?.takeIf { it.isNotEmpty() && it[0].isDigit() }

    /** Segment-wise semantic compare; "5.2" is newer than "5.1.9", equal is not newer. */
    internal fun isNewer(candidate: String, current: String): Boolean {
        if (candidate == "Unknown" || current == "Unknown") return false
        val candidateParts = candidate.split('.').map { segmentNumber(it) }
        val currentParts = current.split('.').map { segmentNumber(it) }
        for (index in 0 until maxOf(candidateParts.size, currentParts.size)) {
            val c = candidateParts.getOrElse(index) { 0L }
            val k = currentParts.getOrElse(index) { 0L }
            if (c != k) return c > k
        }
        return false
    }

    private fun segmentNumber(segment: String): Long =
        segment.takeWhile(Char::isDigit).toLongOrNull() ?: 0L
}

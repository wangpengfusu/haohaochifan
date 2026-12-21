package app.chompass.services.update

import android.content.Context
import app.chompass.services.ai.FoodAnalysisService
import app.chompass.services.ai.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Stable releases and preview packages have separate update channels. */
object AndroidUpdateChecker {
    const val RELEASE_PACKAGE_NAME = "app.chompass"
    const val RELEASES_URL = "https://github.com/wangpengfusu/haohaochifan/releases"

    private const val RELEASES_API =
        "https://api.github.com/repos/wangpengfusu/haohaochifan/releases"
    private val previewTag = Regex("""preview-\d{8}-[0-9a-f]{7,40}""")
    private val versionLine = Regex("""(?m)^Android versionCode: (\d+)\r?$""")

    /** Short budget: the check rides the app start and must never hold it. */
    private val client: OkHttpClient by lazy {
        FoodAnalysisService.defaultClient.newBuilder()
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    private fun isPreview(context: Context) = context.packageName == "$RELEASE_PACKAGE_NAME.debug"

    fun currentVersion(context: Context): String {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (isPreview(context)) return "preview-" + info.versionCode
        return info.versionName?.substringBefore("-")?.ifBlank { null } ?: "Unknown"
    }

    suspend fun check(context: Context, current: String): AndroidUpdateState = withContext(Dispatchers.IO) {
        val preview = isPreview(context)
        val url = if (preview) "$RELEASES_API?per_page=100" else "$RELEASES_API/latest"
        try {
            val request = Request.Builder().url(url).build()
            client.newCall(request).await().use { response ->
                updateState(current, preview, response.code, response.body?.string().orEmpty())
            }
        } catch (_: IOException) {
            AndroidUpdateState.Failed(current)
        }
    }

    private fun previewCode(row: JSONObject): Int? {
        if (row.optBoolean("draft") || !row.optBoolean("prerelease") ||
            !previewTag.matches(row.optString("tag_name"))) return null
        val assets = row.optJSONArray("assets") ?: return null
        val hasApk = (0 until assets.length()).any {
            assets.optJSONObject(it)?.optString("name") == "haohaochifan-android-preview.apk"
        }
        if (!hasApk) return null
        return versionLine.find(row.optString("body"))?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it in 1_000_001..2_100_000_000 }
    }

    internal fun updateState(current: String, preview: Boolean, status: Int, body: String): AndroidUpdateState {
        if (status == 404 && !preview) return AndroidUpdateState.NoRelease(current, false)
        if (status !in 200..299) return AndroidUpdateState.Failed(current)
        if (preview) {
            val installed = current.removePrefix("preview-").toIntOrNull() ?: return AndroidUpdateState.Failed(current)
            val releases = try {
                JSONArray(body)
            } catch (_: JSONException) {
                return AndroidUpdateState.Failed(current)
            }
            val code = (0 until releases.length()).mapNotNull { index ->
                releases.optJSONObject(index)?.let(::previewCode)
            }.maxOrNull() ?: return AndroidUpdateState.NoRelease(current, true)
            val latest = "preview-$code"
            return if (code > installed) AndroidUpdateState.Available(current, latest, true)
            else AndroidUpdateState.UpToDate(current, latest)
        }
        val latest = parseLatestVersion(body) ?: return AndroidUpdateState.Failed(current)
        return if (isNewer(latest, current)) AndroidUpdateState.Available(current, latest)
        else AndroidUpdateState.UpToDate(current, latest)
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

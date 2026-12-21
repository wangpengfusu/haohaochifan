package app.chompass.services.update

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Update-check comparison contract: GitHub tag_name parsing (v-prefix, junk
 * tags) and the segment-wise semantic compare that decides the badge.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AndroidUpdateCheckerTest {
    private fun releaseJson(tag: String): String =
        """{"id":1,"tag_name":"$tag","name":"Chompass $tag","draft":false,"prerelease":false}"""

    @Test
    fun `parses tag_name and strips the v prefix`() {
        assertEquals("5.1.0", AndroidUpdateChecker.parseLatestVersion(releaseJson("v5.1.0")))
        assertEquals("5.1.0", AndroidUpdateChecker.parseLatestVersion(releaseJson("5.1.0")))
    }

    @Test
    fun `rejects missing empty and non-numeric tags`() {
        assertNull(AndroidUpdateChecker.parseLatestVersion("""{"tag_name":""}"""))
        assertNull(AndroidUpdateChecker.parseLatestVersion("""{"tag_name":"nightly"}"""))
        assertNull(AndroidUpdateChecker.parseLatestVersion("""{"message":"Not found"}"""))
        assertNull(AndroidUpdateChecker.parseLatestVersion("not json at all"))
    }

    @Test
    fun `newer release is detected across segment counts`() {
        assertTrue(AndroidUpdateChecker.isNewer("5.2.0", "5.1.0"))
        assertTrue(AndroidUpdateChecker.isNewer("5.2", "5.1.9"))
        assertTrue(AndroidUpdateChecker.isNewer("6.0", "5.9.9"))
        assertTrue(AndroidUpdateChecker.isNewer("5.1.1", "5.1"))
    }

    @Test
    fun `equal and older versions are not newer`() {
        assertFalse(AndroidUpdateChecker.isNewer("5.1.0", "5.1.0"))
        assertFalse(AndroidUpdateChecker.isNewer("5.1", "5.1.0"))
        assertFalse(AndroidUpdateChecker.isNewer("5.0.9", "5.1.0"))
        assertFalse(AndroidUpdateChecker.isNewer("Unknown", "5.1.0"))
    }
    @Test
    fun previewBuildsAreOrderedByCodeWithinTheSameDay() {
        fun release(hash: String, code: Int) = """
            {"tag_name":"preview-20261220-$hash","prerelease":true,"draft":false,
             "body":"Notes\nAndroid versionCode: $code\r\n","assets":[{"name":"haohaochifan-android-preview.apk"}]}
        """.trimIndent()
        val older = release("bbbbbbb", 1000001)
        val newer = release("aaaaaaa", 1000002)
        val oldFormat = older.replace("Android versionCode: 1000001", "")
        val draft = release("ccccccc", 1000003).replace("false", "true")
        val noApk = release("ddddddd", 1000004).replace("preview.apk", "other.apk")
        val list = "[$older,$newer,$draft,$noApk,$oldFormat]"
        fun state(current: String, body: String) = AndroidUpdateChecker.updateState(current, true, 200, body)
        assertEquals(AndroidUpdateState.Available("preview-1000001", "preview-1000002", true),
            state("preview-1000001", list))
        assertTrue(state("preview-1000002", list) is AndroidUpdateState.UpToDate)
        assertTrue(state("preview-1000003", list) is AndroidUpdateState.UpToDate)
        assertTrue(state("preview-1000001", "[$oldFormat]") is AndroidUpdateState.NoRelease)
        assertTrue(state("preview-1000001", "malformed") is AndroidUpdateState.Failed)
    }

    @Test
    fun distinguishesNoStableReleaseFromRequestFailure() {
        assertEquals(AndroidUpdateState.NoRelease("6.3.1", false),
            AndroidUpdateChecker.updateState("6.3.1", false, 404, ""))
        assertTrue(AndroidUpdateChecker.updateState("6.3.1", false, 503, "") is AndroidUpdateState.Failed)
        assertTrue(AndroidUpdateChecker.updateState("preview-1000001", true, 404, "") is AndroidUpdateState.Failed)
        assertTrue(AndroidUpdateChecker.updateState("6.3.1", false, 200, releaseJson("v6.3.2")) is AndroidUpdateState.Available)
    }
}

package app.chompass.ui.coach

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoachComposerTest {
    @get:Rule val compose = createComposeRule()
    @Test fun imageOnlySendRemainsClickableInsideSmallScreenCardAndCanRetry() {
        var sends = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
                MaterialTheme {
                    var error by remember { mutableStateOf<String?>(null) }
                    Box(Modifier.width(320.dp)) {
                        InputBar(value = "", onValueChange = {}, attachedImageBytes = byteArrayOf(1), sending = false,
                            imageError = error, onPickImage = {}, onCaptureImage = {}, onRemoveImage = {},
                            onSend = { sends++; error = "发送失败，图片已保留，点箭头重试。" })
                    }
                }
            }
        }
        val card = compose.onNodeWithTag("coach-composer").fetchSemanticsNode().boundsInRoot
        val send = compose.onNodeWithTag("coach-send").assertIsEnabled().assertIsDisplayed()
        val bounds = send.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.left >= card.left && bounds.right <= card.right && bounds.bottom <= card.bottom)
        assertTrue(bounds.width >= 48f && bounds.height >= 48f)
        send.performClick()
        compose.onNodeWithText("发送失败，图片已保留，点箭头重试。").assertExists()
        compose.onNodeWithText("已选 1 张图片").assertExists()
        send.performClick()
        assertEquals(2, sends)
    }
    @Test fun loadingBlocksSendingAndMediaMenuProvidesBothSources() {
        var loading by mutableStateOf(true)
        var picked = false
        compose.setContent {
            MaterialTheme {
                InputBar("", {}, null, false, imageLoading = loading, onPickImage = { picked = true },
                    onCaptureImage = {}, onRemoveImage = {}, onSend = { fail("must not send") })
            }
        }
        compose.onNodeWithText("正在读取图片…").assertExists()
        compose.onNodeWithTag("coach-send").assertDoesNotExist()
        compose.runOnIdle { loading = false }
        compose.onNodeWithTag("coach-send").assertIsNotEnabled()
        compose.onNodeWithContentDescription("添加图片或拍照").performClick()
        compose.onNodeWithText("拍照").assertExists()
        compose.onNodeWithText("相册选图").performClick()
        assertTrue(picked)
    }
    @Test fun imageReadsAreBoundedAndRejectOversize() {
        assertArrayEquals(byteArrayOf(1,2), readCoachPhoto(byteArrayOf(1,2).inputStream(), 2))
        assertTrue(runCatching { readCoachPhoto(byteArrayOf(1,2,3).inputStream(), 2) }.isFailure)
    }
}

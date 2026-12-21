package app.chompass.ui.coach

import android.app.Application
import androidx.compose.foundation.lazy.rememberLazyListState
import app.chompass.models.ChatMessage
import app.chompass.services.ai.FoodCompanion
import app.chompass.services.ai.FoodCompanionUiState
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

    @Test fun companionCollapsesCompletelyAndRestartsForReplayAndEachPhoto() {
        compose.mainClock.autoAdvance = false
        var companion by mutableStateOf(FoodCompanionUiState())
        val message = ChatMessage(role = ChatMessage.Role.ASSISTANT, content = "First reply")
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MaterialTheme {
                    val listState = rememberLazyListState()
                    CompanionConversation(listState, Modifier.width(320.dp), state = companion) {
                        MessageList(listOf(message), sending = false, error = null, listState = listState)
                    }
                }
            }
        }
        val greeting = compose.onNodeWithText("What did you eat today? Show me!")
        val mascot = compose.onNodeWithContentDescription("Luli")
        val reply = compose.onNodeWithText("First reply")
        fun top() = reply.fetchSemanticsNode().boundsInRoot.top
        fun advance(ms: Long) {
            // Measure newly composed content before advancing its enter animation.
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(ms - 16)
            compose.waitForIdle()
        }
        advance(2_900)
        greeting.assertIsDisplayed()
        val expanded = top()
        advance(400)
        greeting.assertDoesNotExist()
        val collapsed = top()
        assertTrue(expanded - collapsed >= 52f)
        val target = mascot.assertHasClickAction().fetchSemanticsNode().boundsInRoot
        assertTrue(target.width >= 48f && target.right <= reply.fetchSemanticsNode().boundsInRoot.left)
        mascot.performClick()
        advance(2_500)
        greeting.assertExists().assertIsDisplayed()
        companion = FoodCompanionUiState(loading = true, revision = 1)
        advance(2_500)
        val loading = compose.onNodeWithText("Let me take a closer look…")
        loading.assertIsDisplayed()
        companion = FoodCompanionUiState(loading = true, revision = 2)
        advance(2_500)
        loading.assertIsDisplayed()
        companion = FoodCompanionUiState(
            food = FoodCompanion("饺子", "bowl", "#ffcc88", listOf("第一句。", "第二句。")),
            revision = 2,
        )
        advance(2_900)
        loading.assertDoesNotExist()
        val result = compose.onNodeWithText("第一句。\n第二句。")
        result.assertIsDisplayed()
        advance(400)
        result.assertDoesNotExist()
        assertEquals(collapsed, top(), 1f)
        mascot.performClick()
        advance(300)
        result.assertIsDisplayed()
    }

    @Test fun historyControlRetriesAndPrependsWithoutLosingTheExistingMessage() {
        val latest = ChatMessage(role = ChatMessage.Role.USER, content = "Latest")
        val earlier = ChatMessage(role = ChatMessage.Role.USER, content = "Previous")
        var items by mutableStateOf(listOf(latest))
        var failed by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                MessageList(
                    messages = items, sending = false, error = null, listState = rememberLazyListState(),
                    historyFailed = failed,
                    onLoadHistory = if (items.size == 1) ({
                        if (failed) items = listOf(earlier, latest)
                        failed = !failed
                    }) else null,
                )
            }
        }
        compose.onNodeWithText("Load earlier messages").performClick()
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("Previous").assertIsDisplayed()
        compose.onNodeWithText("Latest").assertIsDisplayed()
        compose.onNodeWithText("Load earlier messages").assertDoesNotExist()
    }
    @Test fun imageOnlySendRemainsClickableInsideSmallScreenCardAndCanRetry() {
        var sends = 0
        val image = java.io.ByteArrayOutputStream().use { out ->
            val bitmap = android.graphics.Bitmap.createBitmap(80, 60, android.graphics.Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.rgb(158, 180, 120))
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
            bitmap.recycle()
            out.toByteArray()
        }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
                MaterialTheme {
                    var error by remember { mutableStateOf<String?>(null) }
                    Box(Modifier.width(320.dp)) {
                        InputBar(value = "", onValueChange = {}, attachedImageBytes = image, sending = false,
                            imageError = error, onPickImage = {}, onCaptureImage = {}, onRemoveImage = {},
                            onRecommend = {}, onSend = { sends++; error = "发送失败，图片已保留，点箭头重试。" })
                    }
                }
            }
        }
        val card = compose.onNodeWithTag("coach-composer").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("coach-tags").assertDoesNotExist()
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
    @Test fun loadingBlocksSendingAndTypingKeepsBothImageSourcesInMenu() {
        var loading by mutableStateOf(true)
        var picked = false
        compose.setContent {
            MaterialTheme {
                var input by remember { mutableStateOf("") }
                InputBar(input, { input = it }, null, false, imageLoading = loading, onPickImage = { picked = true },
                    onCaptureImage = {}, onRecommend = {}, onRemoveImage = {}, onSend = { fail("must not send") })
            }
        }
        compose.onNodeWithText("正在读取图片…").assertExists()
        compose.onNodeWithTag("coach-send").assertDoesNotExist()
        compose.onNodeWithTag("coach-tags").assertDoesNotExist()
        compose.runOnIdle { loading = false }
        compose.onNodeWithTag("coach-send").assertIsNotEnabled()
        compose.onNodeWithTag("coach-text").performTextInput("今天")
        compose.onNodeWithTag("coach-tags").assertDoesNotExist()
        compose.onNodeWithContentDescription("添加图片或打开餐食操作").performClick()
        compose.onNodeWithText("拍照").assertExists()
        compose.onNodeWithText("相册选图").performClick()
        assertTrue(picked)
    }
    @Test fun fixedShortcutsSitBelowEditorAndOtherActionsStayInPlusMenu() {
        var recommended = false
        var captured = false
        var selected = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
                Box(Modifier.width(320.dp)) {
                    InputBar("", {}, null, false, onPickImage = {}, onCaptureImage = { captured = true },
                        onRecommend = { recommended = true }, onRemoveImage = {}, onSend = { fail("empty draft") },
                        menuItems = listOf(
                            CoachInputTag("记一餐") {},
                            CoachInputTag("拍菜单选餐") {},
                            CoachInputTag("补营养", "补营养：饺子") { selected = true },
                            CoachInputTag("周回顾") {},
                        ))
                }
            }
        }
        val tags = compose.onNodeWithTag("coach-tags")
        val composer = compose.onNodeWithTag("coach-composer").fetchSemanticsNode().boundsInRoot
        val editor = compose.onNodeWithTag("coach-text").fetchSemanticsNode().boundsInRoot
        val bounds = tags.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.left >= composer.left && bounds.right <= composer.right &&
            bounds.top >= editor.bottom && bounds.bottom <= composer.bottom)
        compose.onAllNodes(hasAnyAncestor(hasTestTag("coach-tags")) and hasClickAction()).assertCountEquals(2)
        compose.onNodeWithText("不知道吃什么，Luli推荐").assertIsDisplayed().performClick()
        assertTrue(recommended)
        assertFalse(captured)
        compose.onNodeWithText("吃完拍照").assertIsDisplayed().performClick()
        assertTrue(captured)
        val menu = listOf("相册选图", "记一餐", "拍菜单选餐", "补营养", "周回顾")
        menu.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        compose.onNodeWithContentDescription("添加图片或打开餐食操作").performClick()
        menu.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose.onNodeWithText("拍照").assertDoesNotExist()
        compose.onNodeWithContentDescription("补营养：饺子").performClick()
        assertTrue(selected)
        compose.onNodeWithText("补营养").assertDoesNotExist()
        tags.assertIsDisplayed()
    }

    @Test fun draftSurvivesScreenRemovalAndClearsOnlyAfterSuccess() {
        val draft = CoachComposerDraft().apply { text = "看看这杯饮料"; image = byteArrayOf(1, 2); error = "发送失败" }
        var visible by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (visible) InputBar(draft.text, { draft.text = it }, draft.image, false,
                    imageError = draft.error, onPickImage = {}, onCaptureImage = {}, onRecommend = {},
                    onRemoveImage = { draft.removeImage() }, onSend = { draft.sent() })
            }
        }
        compose.runOnIdle { visible = false }
        compose.onNodeWithTag("coach-text").assertDoesNotExist()
        compose.runOnIdle { visible = true }
        compose.onNodeWithText("看看这杯饮料").assertExists()
        compose.onNodeWithText("已选 1 张图片").assertExists()
        compose.onNodeWithText("发送失败").assertExists()
        compose.onNodeWithTag("coach-send").performClick()
        compose.onNodeWithText("已选 1 张图片").assertDoesNotExist()
        assertEquals("", draft.text)
        assertNull(draft.image)
        assertNull(draft.error)
    }
    @Test fun imageReadsAreBoundedAndRejectOversize() {
        assertArrayEquals(byteArrayOf(1,2), readCoachPhoto(byteArrayOf(1,2).inputStream(), 2))
        assertTrue(runCatching { readCoachPhoto(byteArrayOf(1,2,3).inputStream(), 2) }.isFailure)
    }
}

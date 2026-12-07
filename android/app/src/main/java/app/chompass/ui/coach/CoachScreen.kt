package app.chompass.ui.coach

import app.chompass.data.confirmCoachDetails
import app.chompass.data.coachPlanDraft
import app.chompass.data.coachGuide
import app.chompass.data.saveCoachGuide
import app.chompass.models.ChatMessage
import app.chompass.models.CoachGuide
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.OutlinedTextField
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import app.chompass.ui.components.pressScale
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.ByteArrayOutputStream
import app.chompass.AppContainer
import app.chompass.R
import app.chompass.models.SpeechLanguage
import app.chompass.models.SpeechProvider
import app.chompass.services.decodeSampledBitmap
import app.chompass.ui.components.ChompassDialog
import app.chompass.ui.components.ChompassDialogActions
import app.chompass.ui.components.contentMaxWidth
import app.chompass.ui.components.InAppCameraCaptureDialog
import app.chompass.ui.components.gramsText
import app.chompass.ui.components.energyText
import app.chompass.ui.navigation.BottomNavDockedControlPadding

/**
 * Verbatim port of struct ChatView in
 * ios/calorietracker/Views/ChatView.swift.
 *
 * Layout (top to bottom):
 *   - TopAppBar with "Coach" title + reset icon (disabled when empty)
 *   - empty state OR message list (weight 1f)
 *   - horizontal scrolling promptChips (always visible)
 *   - capsule input bar with gradient send button
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CoachScreen(container: AppContainer, onPlan: () -> Unit = {}) {
    val vm: CoachViewModel = viewModel(factory = CoachViewModel.Factory(container))
    val ui by vm.ui.collectAsState()
    var input by remember { mutableStateOf("") }
    val requestedConversation by CoachRequests.pending.collectAsState()
    LaunchedEffect(requestedConversation, ui.connected, ui.sending) {
        val request = requestedConversation
        if (request != null && ui.connected && !ui.sending) {
            CoachRequests.pending.value = null
            vm.send(request)
        }
    }
    val draftPlan by container.prefs.coachPlanDraft.collectAsState(initial = null)
    val storedGuide by container.prefs.coachGuide.collectAsState(initial = null)
    val profile by container.profileRepository.profile.collectAsState(initial = null)
    val plan by container.prefs.fitnessPlan.collectAsState(initial = null)
    val guide = storedGuide?.let {
        val stage = if (it.stage == CoachGuide.Stage.PROFILE && profile != null) CoachGuide.Stage.PLAN else it.stage
        it.copy(stage = if (stage == CoachGuide.Stage.PLAN && plan != null) CoachGuide.Stage.DONE else stage)
    }
    val scope = rememberCoroutineScope()
    var savingGuide by remember { mutableStateOf(false) }
    var guideError by remember { mutableStateOf("") }
    fun saveGuide(next: CoachGuide, openPlan: Boolean = false) {
        if (savingGuide) return
        savingGuide = true
        scope.launch {
            try {
                if (next.stage == CoachGuide.Stage.PLAN && next.facts().isNotEmpty()) container.prefs.confirmCoachDetails(next) else container.prefs.saveCoachGuide(next)
                guideError = ""
                if (openPlan) vm.send("请根据我们聊过的信息，帮我制定一份完整、容易开始的健身计划草案。")
            } catch (ex: java.io.IOException) { guideError = "保存失败，请重试。" }
            finally { savingGuide = false }
        }
    }
    val keyPrompt = remember { ChatMessage(role = ChatMessage.Role.ASSISTANT, content = "把你的百炼 Key 发给我吧。") }
    var attachedImageBytes by remember { mutableStateOf<ByteArray?>(null) }
                onRemoveImage = { attachedImageBytes = null; attachedThumbnail = null; imageError = null },

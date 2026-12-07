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
    var imageLoading by remember { mutableStateOf(false) }
    var imageError by remember { mutableStateOf<String?>(null) }
    var showCameraCapture by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var showResetConfirm by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    // Dismiss the keyboard when the USER drags the chat (DragInteraction only —
    // the auto-scroll after sending a message must not steal focus).
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                keyboard?.hide()
                focusManager.clearFocus()
            }
        }
    }

    fun hideKeyboard() {
        focusManager.clearFocus()
        keyboard?.hide()
    }

    fun loadPhoto(read: () -> ByteArray) {
        if (imageLoading || ui.sending) return
        imageLoading = true
        imageError = null
        scope.launch {
            try {
                val prepared = withContext(Dispatchers.IO) {
                    val bytes = read()
                    require(bytes.size <= 20 * 1024 * 1024) { "图片太大，请选择 20 MB 以内的图片。" }
                    resizedJpeg(bytes, 1600, 78) ?: error("无法读取这张图片，请重新选择。")
                }
                attachedImageBytes = prepared
            } catch (e: Exception) {
                ensureActive()
                imageError = "图片读取失败，请换一张或重新选择（最大 20 MB）。"
            } finally { imageLoading = false }
        }
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) loadPhoto {
            ctx.contentResolver.openInputStream(uri)?.use { readCoachPhoto(it) }
                ?: error("无法打开图片")
        }
    }

    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) showCameraCapture = true
    }

    fun openCamera() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            showCameraCapture = true
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    fun sendCurrentDraft(textOverride: String? = null) {
        val image = attachedImageBytes
        val trimmed = (textOverride ?: input).trim()
        if (trimmed.isEmpty() && image == null) return
        if (ui.sending || imageLoading) return
        if (!ui.connected || trimmed.contains("sk-", ignoreCase = true)) {
            input = ""
            attachedImageBytes = null
            vm.send(trimmed)
            return
        }
        hideKeyboard()
        imageError = null
        vm.send(trimmed, imageBytes = image, thumbnailBytes = image) { success ->
            if (success) {
                input = ""
                attachedImageBytes = null
            } else if (image != null) {
                imageError = "发送失败，图片已保留，点箭头重试。"
            }
        }
    }

    // Inline (WhatsApp-style) voice recorder — records with whatever STT provider
    // the user has configured and drops the transcript straight into the send path.
    val voiceScope = rememberCoroutineScope()
    val voiceProvider by container.prefs.selectedSpeechProvider
        .collectAsState(initial = SpeechProvider.NATIVE)
    val voiceLanguage by container.prefs.selectedSpeechLanguage(voiceProvider)
        .collectAsState(initial = SpeechLanguage.defaultFor(voiceProvider))
    val voice = remember {
        CoachVoiceController(
            ctx,
            container,
            voiceScope,
            onTranscript = { text -> sendCurrentDraft(text) },
            onVoiceError = { res -> vm.onVoiceError(res) },
        )
    }
    LaunchedEffect(voiceProvider, voiceLanguage) {
        voice.provider = voiceProvider
        voice.nativeLocale = voiceLanguage.nativeLocaleTag()
    }

    LaunchedEffect(ui.messages.size, ui.sending, ui.connected, guide?.stage, ui.error, draftPlan, ui.pendingDetails) {
        if (ui.messages.isNotEmpty()) {
            val showGuide = !ui.connected || guide?.stage != CoachGuide.Stage.DONE || draftPlan != null || ui.pendingDetails != null || ui.savedNotice != null
            val last = ui.messages.lastIndex + (if (showGuide) 1 else 0) + (if (ui.error != null) 1 else 0)
            listState.animateScrollToItem(last)
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            // iOS Coach: centered "Coach" title, with a small circular dark
            // chip on the right wrapping a counterclockwise arrow reset icon.
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.coach_title), fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = Color.Transparent
                ),
                actions = {
                    val canReset = ui.messages.isNotEmpty() && !ui.sending
                    val resetInteraction = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .padding(end = 12.dp)
                            .minimumInteractiveComponentSize()
                            .pressScale(resetInteraction, enabled = canReset)
                            .clickable(interactionSource = resetInteraction, indication = LocalIndication.current, enabled = canReset) { showResetConfirm = true },
                        contentAlignment = Alignment.Center
                    ) {
                        // 34dp visual circle inside the 48dp touch target.
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.10f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Filled.Replay,
                                contentDescription = stringResource(R.string.coach_reset_chat_a11y),
                                tint = if (canReset)
                                    MaterialTheme.colorScheme.onBackground
                                else MaterialTheme.colorScheme.outline,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        // The app is edge-to-edge, so the IME would otherwise overlay the input bar.
        // Lift the whole column above the keyboard (imePadding) with a small gap; when
        // the keyboard is down, keep the docked-nav clearance instead.
        // Keyboard-down clearance = the nav-bar system inset (from the Scaffold) plus the
        // docked-control padding, so the bar clears the floating bottom nav.
        val restClearance = padding.calculateBottomPadding() + BottomNavDockedControlPadding
        Column(
            Modifier
                .contentMaxWidth()
                .padding(top = padding.calculateTopPadding())
                // Track the keyboard rigidly: bottom inset = max(ime, rest clearance).
                // windowInsetsPadding animates it in the layout phase, so the bar sits
                // tight on the keyboard with no bounce and no floaty gap (a plain
                // conditional pad jumps discretely against the smooth IME animation).
                .windowInsetsPadding(
                    WindowInsets.ime
                        .union(WindowInsets(bottom = restClearance))
                        .only(WindowInsetsSides.Bottom)
                )
        ) {
            Row {
            }
            // Top region — empty state OR message list
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        detectTapGestures(onTap = { hideKeyboard() })
                    }
            ) {
                if (ui.connected && guide?.stage == CoachGuide.Stage.DONE && ui.messages.isEmpty() && ui.error == null && draftPlan == null && ui.pendingDetails == null && ui.savedNotice == null) {
                    EmptyState(modifier = Modifier.fillMaxSize())
                } else {
                    val resolvedError = ui.error ?: ui.errorRes?.let { stringResource(it) }
                    MessageList(
                        messages = ui.messages,
                        sending = ui.sending,
                        error = resolvedError ?: guideError.takeIf { it.isNotBlank() },
                        listState = listState,
                        modifier = Modifier.fillMaxSize(),
                        guide = when {
                            !ui.connected -> ({ MessageBubble(keyPrompt) })
                            draftPlan != null || ui.pendingDetails != null || ui.savedNotice != null -> ({
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    ui.pendingDetails?.let { details ->
                                        CoachGuideCard(details.copy(stage = CoachGuide.Stage.PROFILE), vm::confirmDetails, {}, ui.sending,
                                            onSkip = vm::dismissDetails, confirming = true)
                                    }
                                    draftPlan?.let { draft -> CoachPlanCard(draft, ui.sending) { vm.confirmPlan(draft, it) } }
                                    if (draftPlan == null && ui.pendingDetails == null && guide?.stage == CoachGuide.Stage.PLAN) {
                                        CoachGuideCard(guide, { saveGuide(it) }, { saveGuide(guide.copy(stage = CoachGuide.Stage.DONE), true) }, savingGuide || ui.sending)
                                    }
                                    ui.savedNotice?.let { notice ->
                                        Text(notice, Modifier.padding(horizontal = 16.dp))
                                        if (plan != null) TextButton(onClick = onPlan) { Text("查看我的健身计划") }
                                    }
                                }
                            })
                            guide != null && guide.stage != CoachGuide.Stage.DONE -> ({
                                CoachGuideCard(guide, { saveGuide(it) }, { saveGuide(guide.copy(stage = CoachGuide.Stage.DONE), true) }, savingGuide || ui.sending)
                            })
                            else -> null
                        },
                    )
                }
            }

            // promptChips — horizontal strip; an explicitly empty stored selection
            // hides it (#155). PromptChipRow returns early on empty.
            if (ui.connected && guide?.stage == CoachGuide.Stage.DONE) PromptChipRow(
                chips = ui.suggestions,
                enabled = !ui.sending,
                onTap = { prompt ->
                    sendCurrentDraft(prompt)
                }
            )

            // input bar — capsule with gradient send button
            if (!ui.connected) {
                OutlinedTextField(value = input, onValueChange = { input = it }, singleLine = true,
                    enabled = !ui.sending, placeholder = { Text("百炼 Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { sendCurrentDraft() }),
                    trailingIcon = { TextButton(enabled = !ui.sending && input.isNotBlank(), onClick = { sendCurrentDraft() }) { Text("发送") } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp))
            } else InputBar(
                value = input,
                onValueChange = { input = it },
                attachedImageBytes = attachedImageBytes,
                sending = ui.sending,
                imageLoading = imageLoading,
                imageError = imageError,
                onPickImage = {
                    photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onCaptureImage = { openCamera() },
                voice = voice,
                onRemoveImage = { attachedImageBytes = null; imageError = null },
                onSend = { sendCurrentDraft() }
            )
        }
    }

    if (showCameraCapture) {
        InAppCameraCaptureDialog(
            onCapture = { bytes ->
                showCameraCapture = false
                loadPhoto { bytes }
            },
            onDismiss = { showCameraCapture = false }
        )
    }

    ui.pendingFood?.let { entry ->
        ChompassDialog(onDismissRequest = { vm.discardPending() }) {
            Text(stringResource(R.string.coach_confirm_log_food_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                stringResource(
                    R.string.coach_confirm_log_food_summary,
                    entry.name,
                    energyText(entry.calories),
                    gramsText(entry.protein),
                    gramsText(entry.carbs),
                    gramsText(entry.fat),
                ),
                style = MaterialTheme.typography.bodyMedium
            )
            ChompassDialogActions(
                primaryText = stringResource(R.string.action_log),
                onPrimary = { vm.confirmPendingFood() },
                dismissText = stringResource(R.string.action_cancel),
                onDismiss = { vm.discardPending() }
            )
        }
    }

    ui.pendingWeight?.let { entry ->
        ChompassDialog(onDismissRequest = { vm.discardPending() }) {
            Text(stringResource(R.string.coach_confirm_log_weight_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.kg_value_format, entry.weightKg), style = MaterialTheme.typography.bodyMedium)
            ChompassDialogActions(
                primaryText = stringResource(R.string.action_log),
                onPrimary = { vm.confirmPendingWeight() },
                dismissText = stringResource(R.string.action_cancel),
                onDismiss = { vm.discardPending() }
            )
        }
    }

    ui.pendingWater?.let { entry ->
        ChompassDialog(onDismissRequest = { vm.discardPending() }) {
            Text(stringResource(R.string.coach_confirm_log_water_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                stringResource(
                    R.string.value_unit_format,
                    entry.milliliters,
                    stringResource(R.string.unit_ml),
                ),
                style = MaterialTheme.typography.bodyMedium
            )
            ChompassDialogActions(
                primaryText = stringResource(R.string.action_log),
                onPrimary = { vm.confirmPendingWater() },
                dismissText = stringResource(R.string.action_cancel),
                onDismiss = { vm.discardPending() }
            )
        }
    }

    if (showResetConfirm) {
        ChompassDialog(onDismissRequest = { showResetConfirm = false }) {
            Text(
                stringResource(R.string.coach_reset_dialog_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(stringResource(R.string.coach_reset_dialog_message) + " 已保存的资料与记忆会保留。", style = MaterialTheme.typography.bodyMedium)
            // Destructive primary keeps the error tint; ChompassDialogActions
            // has no destructive slot.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                TextButton(onClick = { showResetConfirm = false }) { Text(stringResource(R.string.action_cancel)) }
                TextButton(onClick = {
                    vm.resetConversation()
                    showResetConfirm = false
                }) { Text(stringResource(R.string.coach_reset_confirm), color = MaterialTheme.colorScheme.error) }
            }
        }
    }

}

private fun resizedJpeg(bytes: ByteArray, maxDimension: Int, quality: Int): ByteArray? {
    // Bounds-sampled decode with EXIF orientation, mirroring the home pipeline:
    // a full-size photo no longer needs an uncompressed full bitmap in memory.
    val bitmap = decodeSampledBitmap(bytes, maxDimension) ?: return null
    return ByteArrayOutputStream().use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), out)
        out.toByteArray().also { bitmap.recycle() }
    }
}

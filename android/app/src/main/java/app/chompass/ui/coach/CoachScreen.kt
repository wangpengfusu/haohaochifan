package app.chompass.ui.coach

import app.chompass.data.confirmCoachDetails
import app.chompass.data.planPreview
import app.chompass.data.coachGuide
import app.chompass.data.saveCoachGuide
import app.chompass.models.ChatMessage
import app.chompass.models.CoachGuide
import kotlinx.coroutines.launch
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import app.chompass.ui.home.MealPanel
import app.chompass.ui.home.MealRequest
import app.chompass.ui.home.mealMessage
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.chompass.AppContainer
import app.chompass.R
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
 *   - Luli companion with a food introduction speech bubble
 *   - empty state OR message list (weight 1f)
 *   - compact composer with contextual tags and attachment preview
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CoachScreen(container: AppContainer, onPlan: () -> Unit = {}, onDiary: (java.time.LocalDate) -> Unit = {}) {
    var mealRequest by remember { mutableStateOf<MealRequest?>(null) }
    val vm: CoachViewModel = viewModel(factory = CoachViewModel.Factory(container))
    val ui by vm.ui.collectAsState()
    val composer = vm.composer
    val requestedConversation by CoachRequests.pending.collectAsState()
    LaunchedEffect(requestedConversation, ui.connected, ui.sending) {
        val request = requestedConversation
        if (request != null && ui.connected && !ui.sending) {
            CoachRequests.pending.value = null
            vm.send(request)
        }
    }
    val preview by container.prefs.planPreview.collectAsState(initial = null)
    val draftPlan = preview?.plan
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
    var showCameraCapture by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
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

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) vm.loadPhoto {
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
        val image = composer.image
        val trimmed = (textOverride ?: composer.text).trim()
        if (trimmed.isEmpty() && image == null) return
        if (ui.sending || composer.loading) return
        if (!ui.connected || trimmed.contains("sk-", ignoreCase = true)) {
            composer.text = ""
            composer.image = null
            vm.send(trimmed)
            return
        }
        hideKeyboard()
        if (mealMessage(trimmed) || image != null && Regex("菜单|帮我挑|选餐|选晚餐|元内").containsMatchIn(trimmed)) {
            mealRequest = MealRequest(trimmed, image, Regex("菜单|帮我挑|选餐|选晚餐|元内").containsMatchIn(trimmed))
            return
        }
        composer.error = null
        vm.send(trimmed, imageBytes = image, thumbnailBytes = composer.thumbnail ?: image) { success ->
            if (success) {
                composer.sent()
            } else if (image != null) {
                composer.error = "发送失败，图片已保留，点箭头重试。"
            }
        }
    }

    var historyAnchor by remember { mutableStateOf<java.util.UUID?>(null) }
    LaunchedEffect(ui.messages.firstOrNull()?.id, ui.historyLoading) {
        if (ui.historyLoading) return@LaunchedEffect
        val anchor = historyAnchor ?: return@LaunchedEffect
        historyAnchor = null
        val index = ui.messages.indexOfFirst { it.id == anchor }
        if (index > 0) listState.scrollToItem(index + if (ui.hasEarlierMessages) 1 else 0)
    }
    LaunchedEffect(ui.messages.lastOrNull()?.id, ui.sending, ui.connected, guide?.stage, ui.error, draftPlan, ui.pendingDetails, ui.memorySources, ui.memorySaved) {
        if (ui.messages.isNotEmpty()) {
            val showGuide = !ui.connected || guide?.stage != CoachGuide.Stage.DONE || draftPlan != null || ui.pendingDetails != null || ui.savedNotice != null || ui.memorySources.isNotEmpty() || ui.memorySaved
            val last = ui.messages.lastIndex + listOf(
                ui.hasEarlierMessages || ui.historyFailed || ui.historyLoading, showGuide,
                ui.sending, ui.error != null || ui.errorRes != null || guideError.isNotBlank(),
            ).count { it }
            listState.animateScrollToItem(last)
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            FoodCompanionHeader()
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
                .fillMaxSize()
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
            // Top region — empty state OR message list
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        detectTapGestures(onTap = { hideKeyboard() })
                    }
            ) {
                if (!ui.historyLoading && !ui.historyFailed && ui.connected && guide?.stage == CoachGuide.Stage.DONE &&
                    ui.messages.isEmpty() && ui.error == null && ui.errorRes == null && draftPlan == null &&
                    ui.pendingDetails == null && ui.savedNotice == null) {
                    EmptyState(modifier = Modifier.fillMaxSize())
                } else {
                    val resolvedError = ui.error ?: ui.errorRes?.let { stringResource(it) }
                    MessageList(
                        messages = ui.messages,
                        sending = ui.sending,
                        error = resolvedError ?: guideError.takeIf { it.isNotBlank() },
                        listState = listState,
                        historyLoading = ui.historyLoading,
                        historyFailed = ui.historyFailed,
                        onLoadHistory = when {
                            ui.hasEarlierMessages -> ({
                                historyAnchor = ui.messages.firstOrNull()?.id
                                vm.loadEarlier()
                            })
                            ui.historyFailed -> vm::observeHistory
                            else -> null
                        },
                        modifier = Modifier.fillMaxSize(),
                        guide = when {
                            !ui.connected -> ({ MessageBubble(keyPrompt) })
                            draftPlan != null || ui.pendingDetails != null || ui.savedNotice != null || ui.memorySources.isNotEmpty() || ui.memorySaved -> ({
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    ui.pendingDetails?.let { details ->
                                        CoachGuideCard(details.copy(stage = CoachGuide.Stage.PROFILE), vm::confirmDetails, {}, ui.sending,
                                            onSkip = vm::dismissDetails, confirming = true)
                                    }
                                    preview?.let { draft ->
                                        if (draft.needsReview) {
                                            Text("计划或个人信息已更新，请核对当前计划后重新预览。")
                                            TextButton(onClick = onPlan) { Text("查看当前计划") }
                                            TextButton(enabled = !ui.sending, onClick = { vm.reviewPlan(draft) }) {
                                                Text("重新预览草案")
                                            }
                                        } else {
                                            CoachPlanCard(draft.plan, ui.sending, plan != null) { edited, through ->
                                                vm.confirmPlan(draft, edited, through)
                                            }
                                        }
                                    }
                                    if (draftPlan == null && ui.pendingDetails == null && guide?.stage == CoachGuide.Stage.PLAN) {
                                        CoachGuideCard(guide, { saveGuide(it) }, { saveGuide(guide.copy(stage = CoachGuide.Stage.DONE), true) }, savingGuide || ui.sending)
                                    }
                                    ui.savedNotice?.let { notice ->
                                        Text(notice, Modifier.padding(horizontal = 16.dp))
                                        if (plan != null) TextButton(onClick = onPlan) { Text("查看我的健身计划") }
                                    }
                                    if (ui.memorySaved) Text("记忆已保存。", Modifier.padding(horizontal = 16.dp))
                                    if (ui.memorySources.isNotEmpty()) {
                                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text("最近一次请求提供给 Luli 的记忆", style = MaterialTheme.typography.titleSmall)
                                            Text("这表示已加入模型上下文，不代表模型逐条引用。", style = MaterialTheme.typography.bodySmall)
                                            ui.memorySources.forEach { memory ->
                                                Text("${memory.key}：${memory.value}", style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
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

            MealPanel(container, java.time.LocalDate.now(), mealRequest,
                onOpened = { composer.sent(); mealRequest = null }, onDiary = onDiary) { pending, record, menu, notice ->
                val prompt = if (ui.connected && guide?.stage == CoachGuide.Stage.DONE &&
                    composer.text.isBlank() && composer.image == null) {
                    ui.suggestions.firstOrNull {
                        it !is CoachPromptChip.Builtin || it.id != "doing_this_week" || plan != null
                    }?.asInputTag { sendCurrentDraft(it) }
                } else null
                InputBar(
                    value = composer.text,
                    onValueChange = { composer.text = it },
                    attachedImageBytes = composer.image,
                    sending = ui.sending,
                    imageLoading = composer.loading,
                    imageError = composer.error,
                    onPickImage = {
                        hideKeyboard()
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    onCaptureImage = { hideKeyboard(); openCamera() },
                    onRecommend = { sendCurrentDraft("下一餐不知道吃什么，Luli 能根据我的口味推荐一下吗？") },
                    onRemoveImage = { composer.removeImage() },
                    onSend = { sendCurrentDraft() },
                    connected = ui.connected,
                    menuItems = listOfNotNull(record, menu, pending, prompt).map { item ->
                        item.copy(action = { hideKeyboard(); item.action() })
                    },
                    notice = notice,
                )
            }
        }
    }

    if (showCameraCapture) {
        InAppCameraCaptureDialog(
            onCapture = { bytes ->
                showCameraCapture = false
                vm.loadPhoto { bytes }
            },
            onDismiss = { showCameraCapture = false }
        )
    }

    ui.memoryProposal?.let { proposal ->
        ChompassDialog(onDismissRequest = vm::dismissMemoryProposal, scrollable = true) {
            val source = proposal.command.draft
            if (source?.ingredient != null) {
                val state by container.coachMemoryRepository.state.collectAsState(initial = null)
                state?.let { current ->
                    if (current.revision == proposal.command.expectedRevision) {
                        IngredientEditor(current, source, vm::confirmMemoryProposal) { choice ->
                            mealRequest = MealRequest(source.text, null, menu = true, ingredient = choice)
                            vm.dismissMemoryProposal()
                        }
                    } else Text("已有记忆发生变化，请重新提出。")
                }
                TextButton(onClick = vm::dismissMemoryProposal) { Text("取消") }
                return@ChompassDialog
            }
            Text("记忆裁决", style = MaterialTheme.typography.titleMedium)
            Text(proposal.decision.message)
            if (proposal.decision.saveable) {
                ChompassDialogActions(
                    primaryText = "确认保存",
                    onPrimary = { vm.confirmMemoryProposal() },
                    dismissText = "不保存",
                    onDismiss = vm::dismissMemoryProposal,
                )
            } else {
                TextButton(onClick = vm::dismissMemoryProposal) { Text("知道了") }
            }
        }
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



}

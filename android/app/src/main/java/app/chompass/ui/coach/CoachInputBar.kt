package app.chompass.ui.coach

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import app.chompass.ui.components.pressScale
import app.chompass.ui.components.PhotoRemoveBadgeScrimAlpha
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chompass.R
import app.chompass.services.decodeSampledBitmap
import app.chompass.ui.navigation.BottomNavDockedControlPadding
import app.chompass.ui.navigation.FloatingPillHeight
import app.chompass.ui.components.isDarkTheme
import app.chompass.ui.theme.CapsuleShape

/**
 * Horizontal scrolling chips.
 *   Capsule (translucent surface + subtle accent tint + hairline stroke)
 *     padding 14h × 9v, footnote rounded medium, calorie text
 */
@Composable
internal fun PromptChipRow(chips: List<CoachPromptChip>, enabled: Boolean, onTap: (String) -> Unit) {
    if (chips.isEmpty()) return
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(chips) { chip ->
            val label = when (chip) {
                is CoachPromptChip.Builtin -> stringResource(chip.labelRes)
                is CoachPromptChip.Custom -> chip.label
            }
            val prompt = when (chip) {
                is CoachPromptChip.Builtin -> label
                is CoachPromptChip.Custom -> chip.prompt
            }
            PromptChip(label, enabled) { onTap(prompt) }
        }
    }
}

@Composable
private fun PromptChip(text: String, enabled: Boolean, onTap: (String) -> Unit) {
    val shape = CapsuleShape
        val borderColor = MaterialTheme.colorScheme.outlineVariant
    val chipInteraction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .clip(shape)
            .pressScale(chipInteraction, enabled = enabled)
            .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.92f))
            .border(0.5.dp, borderColor, shape)
            .clickable(interactionSource = chipInteraction, indication = LocalIndication.current, enabled = enabled) { onTap(text) }
            .padding(horizontal = 14.dp, vertical = 9.dp)
    ) {
        Text(
            text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

/** A compact composer. The attachment is a separate row, never a tall capsule. */
@Composable
internal fun InputBar(
    value: String,
    onValueChange: (String) -> Unit,
    attachedImageBytes: ByteArray?,
    sending: Boolean,
    onPickImage: () -> Unit,
    onCaptureImage: () -> Unit,
    voice: CoachVoiceController? = null,
    imageLoading: Boolean = false,
    imageError: String? = null,
    onRemoveImage: () -> Unit,
    onSend: () -> Unit
) {
    val busy = sending || imageLoading
    val busy = sending || imageLoading
    val canSend = !busy && (value.isNotBlank() || attachedImageBytes != null)
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier.padding(horizontal = 12.dp).padding(top = 4.dp, bottom = 12.dp)
            .fillMaxWidth().testTag("coach-composer")
            .clip(shape).background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), shape)
            .padding(6.dp)
    ) {
        if (attachedImageBytes != null || imageLoading) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(52.dp).clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                    if (imageLoading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else attachedImageBytes?.let { bytes ->
                        val bitmap = rememberDecodedBitmap(bytes) { decodeSampledBitmap(bytes) }
                        bitmap?.let { Image(it.asImageBitmap(), "已选择的图片", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(if (imageLoading) "正在读取图片…" else "已选 1 张图片", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(if (sending) "舟舟正在看图…" else "直接发送，或补充一句", fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onRemoveImage, enabled = !busy, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Close, "移除图片", Modifier.size(18.dp))
                }
            }
        }
        if (imageError != null) Text(imageError, Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (voice != null && voice.phase != VoicePhase.Idle) {
                CoachRecordingIndicator(voice, Modifier.weight(1f))
            } else {
                CoachMediaActions(!busy, onPickImage, onCaptureImage)
                Box(Modifier.weight(1f).padding(horizontal = 6.dp, vertical = 12.dp)) {
                    if (value.isEmpty()) Text(if (attachedImageBytes != null) "想问点什么？（可不填）" else "跟舟舟说说话…",
                        fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    BasicTextField(value, onValueChange, enabled = !busy,
                        textStyle = LocalTextStyle.current.copy(color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
                        maxLines = 4, modifier = Modifier.fillMaxWidth().testTag("coach-text"))
                }
            }
            when {
                busy -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
                voice?.phase == VoicePhase.Locked -> {
                    CoachVoiceCancelButton { voice.cancel() }
                    SendButton(true) { voice.stopAndSend() }
                }
                voice?.phase == VoicePhase.Transcribing -> Unit
                canSend || voice == null -> SendButton(canSend, onSend)
                else -> CoachMicButton(voice)
            }
        }
    }
}

@Composable
internal fun CoachMediaActions(enabled: Boolean, onPickImage: () -> Unit, onCaptureImage: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.Add, "添加图片或拍照", Modifier.size(23.dp), tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("相册选图") }, leadingIcon = { Icon(Icons.Filled.PhotoLibrary, null) },
                onClick = { expanded = false; onPickImage() })
            DropdownMenuItem(text = { Text("拍照") }, leadingIcon = { Icon(Icons.Filled.CameraAlt, null) },
                onClick = { expanded = false; onCaptureImage() })
        }
    }
}

@Composable
private fun SendButton(canSend: Boolean, onClick: () -> Unit) {
    val sendInteraction = remember { MutableInteractionSource() }
    androidx.compose.material3.FilledIconButton(
        onClick = onClick,
        enabled = canSend,
        modifier = Modifier
            .size(48.dp).testTag("coach-send")
            .pressScale(sendInteraction, enabled = canSend),
        interactionSource = sendInteraction,
        colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    ) {
        Icon(
            Icons.Filled.ArrowUpward,
            contentDescription = stringResource(R.string.coach_send_a11y),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun CoachInputBarPreviewStub(value: String, sending: Boolean) {
    InputBar(value, {}, null, sending, {}, {}, onRemoveImage = {}, onSend = {})
}

/** Static coach layout for release screenshot previews (no microphone / camera). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CoachScreenPreviewContent(
    ui: CoachUiState,
    input: String = "",
) {
    val listState = rememberLazyListState()
    val resolvedError = ui.error ?: ui.errorRes?.let { stringResource(it) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.coach_title), fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                actions = {
                    Box(
                        modifier = Modifier
                            .padding(end = 12.dp)
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.10f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.Replay,
                            contentDescription = stringResource(R.string.coach_reset_chat_a11y),
                            tint = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding())
                .padding(bottom = BottomNavDockedControlPadding),
        ) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (ui.messages.isEmpty()) {
                    EmptyState(modifier = Modifier.fillMaxSize())
                } else {
                    MessageList(
                        messages = ui.messages,
                        sending = ui.sending,
                        error = resolvedError,
                        listState = listState,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            PromptChipRow(chips = ui.suggestions, enabled = !ui.sending, onTap = {})
            CoachInputBarPreviewStub(value = input, sending = ui.sending)
        }
    }
}

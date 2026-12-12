package app.chompass.ui.coach

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chompass.R
import app.chompass.services.decodeSampledBitmap
import app.chompass.ui.navigation.BottomNavDockedControlPadding
import app.chompass.ui.theme.CapsuleShape

internal data class CoachInputTag(val label: String, val detail: String = label, val action: () -> Unit)

@Composable
internal fun CoachPromptChip.asInputTag(send: (String) -> Unit): CoachInputTag {
    val label = when (this) {
        is CoachPromptChip.Builtin -> stringResource(labelRes)
        is CoachPromptChip.Custom -> this.label
    }
    val prompt = if (this is CoachPromptChip.Custom) this.prompt else label
    val compactLabel = if (this is CoachPromptChip.Builtin && id == "doing_this_week") "周回顾" else label
    return CoachInputTag(compactLabel, label) { send(prompt) }
}

@Composable
private fun ComposerTags(tags: List<CoachInputTag>) {
    if (tags.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 2.dp).testTag("coach-tags"),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        tags.take(2).forEach { tag ->
            Box(
                Modifier.weight(1f, fill = false).heightIn(min = 40.dp).clip(CapsuleShape)
                    .semantics { if (tag.label != tag.detail) contentDescription = tag.detail }
                    .clickable(role = Role.Button, onClick = tag.action),
                contentAlignment = Alignment.Center) {
                Text(tag.label,
                    modifier = Modifier.background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f), CapsuleShape)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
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
    imageLoading: Boolean = false,
    imageError: String? = null,
    onRemoveImage: () -> Unit,
    onSend: () -> Unit,
    connected: Boolean = true,
    tags: List<CoachInputTag> = emptyList(),
    onMenuMeal: (() -> Unit)? = null,
    notice: String = "",
) {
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
        if (!busy && value.isBlank() && attachedImageBytes == null) ComposerTags(tags)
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
                    Text(if (sending) "Luli正在看图…" else "直接发送，或补充一句", fontSize = 12.sp,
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
            if (connected || onMenuMeal != null) CoachMediaActions(!busy, connected, onPickImage, onCaptureImage, onMenuMeal)
            Box(Modifier.weight(1f).padding(horizontal = 6.dp, vertical = 12.dp)) {
                val placeholder = when {
                    !connected -> "百炼 Key"
                    attachedImageBytes != null -> "想问点什么？（可不填）"
                    else -> "跟Luli说说话…"
                }
                if (value.isEmpty()) Text(placeholder, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                BasicTextField(value, onValueChange, enabled = !busy,
                    textStyle = LocalTextStyle.current.copy(color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send,
                        keyboardType = if (connected) KeyboardType.Text else KeyboardType.Password),
                    keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
                    visualTransformation = if (connected) VisualTransformation.None else PasswordVisualTransformation(),
                    singleLine = !connected, maxLines = 4, modifier = Modifier.fillMaxWidth().testTag("coach-text"))
            }
            if (busy) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            } else {
                SendButton(canSend, onSend)
            }
        }
        if (notice.isNotEmpty()) Text(notice, Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
    }
}

@Composable
private fun CoachMediaActions(
    enabled: Boolean, connected: Boolean, onPickImage: () -> Unit, onCaptureImage: () -> Unit, onMenuMeal: (() -> Unit)?,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.size(48.dp)) {
            val description = when {
                !connected -> "更多餐食操作"
                onMenuMeal != null -> "添加图片或打开餐食操作"
                else -> "添加图片或拍照"
            }
            Icon(Icons.Filled.Add, description,
                Modifier.size(23.dp), tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (connected) {
                DropdownMenuItem(text = { Text("相册选图") }, leadingIcon = { Icon(Icons.Filled.PhotoLibrary, null) },
                    onClick = { expanded = false; onPickImage() })
                DropdownMenuItem(text = { Text("拍照") }, leadingIcon = { Icon(Icons.Filled.CameraAlt, null) },
                    onClick = { expanded = false; onCaptureImage() })
            }
            if (onMenuMeal != null) DropdownMenuItem(text = { Text("拍菜单选餐") },
                onClick = { expanded = false; onMenuMeal() })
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
            FoodCompanionHeader()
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
            val tags = ui.suggestions.take(2).map { it.asInputTag {} }
            InputBar(input, {}, null, ui.sending, {}, {}, onRemoveImage = {}, onSend = {}, tags = tags)
        }
    }
}

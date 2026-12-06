package app.chompass.ui.coach

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.chompass.models.CoachGuide

@Composable
internal fun CoachGuideCard(guide: CoachGuide, onSave: (CoachGuide) -> Unit, onPlan: () -> Unit, busy: Boolean, onSkip: (() -> Unit)? = null, confirming: Boolean = false) {
    var height by remember(guide) { mutableStateOf(guide.heightCm?.toString().orEmpty()) }
    var weight by remember(guide) { mutableStateOf(guide.weightKg?.toString().orEmpty()) }
    var fat by remember(guide) { mutableStateOf(guide.fatPercent?.toString().orEmpty()) }
    var error by remember(guide) { mutableStateOf("") }
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (guide.stage == CoachGuide.Stage.PROFILE) {
                Text(if (confirming) "帮你整理好了，确认一下这些信息。" else "要告诉我一点你的身体信息吗？也可以跳过。")
                GuideNumber("体重（kg）", weight) { weight = it }
                GuideNumber("身高（cm）", height) { height = it }
                GuideNumber("体脂率（%）", fat) { fat = it }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                Row {
                    Button(enabled = !busy, onClick = {
                        try { onSave(guide.withDetails(height, weight, fat)) }
                        catch (e: IllegalArgumentException) { error = e.message.orEmpty() }
                    }) { Text("确认") }
                    TextButton(enabled = !busy, onClick = { if (onSkip != null) onSkip() else onSave(guide.copy(stage = CoachGuide.Stage.PLAN)) }) { Text("跳过") }
                }
            } else {
                Text("要一起制定健身计划吗？")
                Row {
                    Button(enabled = !busy, onClick = onPlan) { Text("制定计划") }
                    TextButton(enabled = !busy, onClick = { onSave(guide.copy(stage = CoachGuide.Stage.DONE)) }) { Text("先聊聊") }
                }
            }
        }
    }
}

@Composable
private fun GuideNumber(label: String, value: String, update: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = update, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
}

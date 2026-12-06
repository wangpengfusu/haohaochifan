package app.chompass.ui.coach

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.chompass.models.FitnessPlan
import app.chompass.models.validatedDraft

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CoachPlanCard(draft: FitnessPlan, busy: Boolean, onConfirm: (FitnessPlan) -> Unit) {
    var editing by remember(draft) { mutableStateOf(false) }
    var title by remember(draft) { mutableStateOf(draft.title) }
    var content by remember(draft) { mutableStateOf(draft.instructions) }
    var days by remember(draft) { mutableStateOf(draft.trainingDays) }
    var minutes by remember(draft) { mutableStateOf(draft.sessionMinutes.toString()) }
    var error by remember(draft) { mutableStateOf("") }
    val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("健身计划草案", style = MaterialTheme.typography.labelLarge)
            if (editing) {
                OutlinedTextField(title, { title = it }, label = { Text("计划名称") }, enabled = !busy)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    weekdays.forEachIndexed { index, label ->
                        val day = index + 1
                        FilterChip(day in days, { days = if (day in days) days - day else days + day },
                            label = { Text("周$label") }, enabled = !busy)
                    }
                }
                OutlinedTextField(minutes, { minutes = it }, label = { Text("每次分钟") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), enabled = !busy)
                OutlinedTextField(content, { content = it }, label = { Text("训练内容") },
                    modifier = Modifier.fillMaxWidth(), minLines = 5, enabled = !busy)
            } else {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(days.sorted().joinToString("、") { "周${weekdays[it - 1]}" } + " · 每次 $minutes 分钟")
                Text(content)
            }
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            Row {
                TextButton(enabled = !busy, onClick = { editing = !editing }) { Text(if (editing) "预览" else "修改") }
                Button(enabled = !busy, onClick = {
                    try { onConfirm(draft.copy(title = title, instructions = content, trainingDays = days,
                        sessionMinutes = minutes.toIntOrNull() ?: 0).validatedDraft()) }
                    catch (e: IllegalArgumentException) { error = e.message.orEmpty() }
                }) { Text("确认计划") }
            }
        }
    }
}

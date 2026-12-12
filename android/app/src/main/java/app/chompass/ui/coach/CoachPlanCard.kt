package app.chompass.ui.coach

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import app.chompass.models.FitnessPlan
import app.chompass.models.PlanNutrition
import app.chompass.models.validatedDraft

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CoachPlanCard(
    draft: FitnessPlan,
    busy: Boolean,
    hasPlan: Boolean,
    onConfirm: (FitnessPlan, LocalDate?) -> Unit,
) {
    var editing by remember(draft) { mutableStateOf(false) }
    var title by remember(draft) { mutableStateOf(draft.title) }
    var content by remember(draft) { mutableStateOf(draft.instructions) }
    var days by remember(draft) { mutableStateOf(draft.trainingDays) }
    var minutes by remember(draft) { mutableStateOf(draft.sessionMinutes.toString()) }
    var calories by remember(draft) { mutableStateOf(draft.nutrition?.calories?.toString().orEmpty()) }
    var protein by remember(draft) { mutableStateOf(draft.nutrition?.proteinG?.toString().orEmpty()) }
    var carbs by remember(draft) { mutableStateOf(draft.nutrition?.carbsG?.toString().orEmpty()) }
    var fat by remember(draft) { mutableStateOf(draft.nutrition?.fatG?.toString().orEmpty()) }
    var guidance by remember(draft) { mutableStateOf(draft.nutrition?.guidance.orEmpty()) }
    var fullGuidance by remember(draft) { mutableStateOf(false) }
    var error by remember(draft) { mutableStateOf("") }
    var temporary by remember(draft) { mutableStateOf(false) }
    var end by remember(draft) { mutableStateOf(LocalDate.now().toString()) }
    val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("饮食与训练计划草案", style = MaterialTheme.typography.labelLarge)
            Text(if (draft.paused) "确认后暂停训练，饮食目标继续保留。" else "确认后按下方日程训练。",
                style = MaterialTheme.typography.bodySmall)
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
            if (editing) {
                Text("每日饮食目标（选填；留空沿用当前目标）")
                listOf(Triple("热量 kcal", calories, { v: String -> calories = v }),
                    Triple("蛋白质 g", protein, { v: String -> protein = v }),
                    Triple("碳水 g", carbs, { v: String -> carbs = v }),
                    Triple("脂肪 g", fat, { v: String -> fat = v })).forEach { (label, value, change) ->
                    OutlinedTextField(value, change, label = { Text(label) }, enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                OutlinedTextField(
                    guidance, { guidance = it }, label = { Text("饮食安排") },
                    supportingText = { Text("建议写两三句话") },
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall,
                    minLines = 2, maxLines = 3, enabled = !busy,
                )
            } else if (calories.isNotBlank()) {
                Text("今日摄入将同步：每天 $calories kcal · 蛋白质 $protein g · 碳水 $carbs g · 脂肪 $fat g")
                val excerpt = mealGuidancePreview(guidance)
                Text(
                    if (fullGuidance) guidance else excerpt.text,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                )
                if (excerpt.hasMore) TextButton(
                    enabled = !busy,
                    onClick = { fullGuidance = !fullGuidance },
                ) {
                    Text(
                        if (fullGuidance) "收起" else "展开全文",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            } else Text("本次只更新训练；今日摄入沿用原饮食目标。")
            if (hasPlan && calories.isNotBlank()) {
                FilterChip(temporary, { temporary = !temporary }, enabled = !busy,
                    label = { Text("仅应用限时饮食目标") })
                if (temporary) {
                    OutlinedTextField(end, { end = it }, enabled = !busy, singleLine = true,
                        label = { Text("截止日（含当天）YYYY-MM-DD") })
                    Text("从今天起替换原临时饮食，训练沿用已有安排。到期恢复届时的长期目标。")
                }
            }
            if (!temporary) Text("确认后生效，也可以在对话中发送“确认计划”。")
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            Row {
                TextButton(enabled = !busy, onClick = { editing = !editing }) { Text(if (editing) "预览" else "修改") }
                Button(enabled = !busy, onClick = {
                    val through = if (temporary && calories.isNotBlank()) {
                        val date = runCatching { LocalDate.parse(end.trim()) }.getOrNull()
                        if (date == null || date < LocalDate.now()) {
                            error = "请填写今天或之后的截止日。"
                            return@Button
                        }
                        date
                    } else null
                    try { onConfirm(draft.copy(title = title, instructions = content, trainingDays = days,
                        sessionMinutes = minutes.toIntOrNull() ?: 0,
                        nutrition = if (listOf(calories, protein, carbs, fat, guidance).all { it.isBlank() }) null else
                            PlanNutrition(calories.toIntOrNull() ?: -1, protein.toIntOrNull() ?: -1,
                                carbs.toIntOrNull() ?: -1, fat.toIntOrNull() ?: -1, guidance).validated()).validatedDraft(), through) }
                    catch (e: IllegalArgumentException) { error = e.message.orEmpty() }
                }) { Text(if (temporary && calories.isNotBlank()) "仅确认限时饮食" else "确认计划") }
            }
        }
    }
}

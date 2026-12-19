package app.chompass.ui.coach

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.chompass.AppContainer
import app.chompass.R
import app.chompass.models.CoachMemory
import app.chompass.models.CoachMemoryCommand
import app.chompass.models.CoachMemoryState
import app.chompass.models.CoachMemoryGraph
import app.chompass.models.MemoryGraphDraft
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Composable
fun CoachMemorySheet(container: AppContainer, onDismiss: () -> Unit) {
    var state by remember { mutableStateOf<CoachMemoryState?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CoachMemory?>(null) }
    var topic by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var phase by remember { mutableStateOf(false) }
    var domain by remember { mutableStateOf("food") }
    var endDay by remember { mutableStateOf("") }
    var editRevision by remember { mutableStateOf(0) }
    var pending by remember { mutableStateOf<CoachMemoryCommand?>(null) }
    var ingredient by remember { mutableStateOf<MemoryGraphDraft?>(null) }
    var preview by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val repo = container.coachMemoryRepository
    LaunchedEffect(repo) {
        try {
            repo.state.collect { next ->
                if (state == null) editRevision = next.revision
                state = next
            }
        } catch (_: Exception) { error = "无法读取记忆，请关闭后重试。原数据未覆盖。" }
    }
    fun submit(command: CoachMemoryCommand) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                repo.commit(command)
                val next = repo.current()
                state = next
                editing = null; topic = ""; value = ""; phase = false; domain = "food"; endDay = ""; editRevision = next.revision
                error = "已保存，后续对话将使用最新信息。"
                ingredient = null
                pending = null
            } catch (e: Exception) { error = e.message ?: "保存失败，请重试。"; pending = null }
            finally { busy = false }
        }
    }
    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().heightIn(max = 650.dp).padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.settings_memory), style = MaterialTheme.typography.titleLarge)
                Text("已确认信息用于相关对话。修改后开启新上下文，旧聊天仍可回看。资料与测量仍由原页面管理。")
                val current = state
                if (current == null) Text("正在读取…") else {
                    Row {
                        Checkbox(checked = current.enabled, enabled = !busy, onCheckedChange = { submit(CoachMemoryCommand(UUID.randomUUID().toString(), current.revision, "enabled", enabled = it)) })
                        Text("在对话和选餐中引用已保存记忆")
                    }
                    Text("此开关仅控制这里的记忆；个人档案、原有背景与业务数据仍按原教练功能引用。", style = MaterialTheme.typography.bodySmall)
                    if (current.enabled) {
                        Text("选餐偏好", style = MaterialTheme.typography.titleMedium)
                        Text("也可以在 Luli 对话中说“记住我的口味”，再描述食材和场景。", style = MaterialTheme.typography.bodySmall)
                        if (ingredient == null) {
                            OutlinedButton(enabled = !busy, onClick = {
                                ingredient = MemoryGraphDraft("", "settings-" + UUID.randomUUID(),
                                    System.currentTimeMillis(), ZoneId.systemDefault().id)
                            }) { Text("添加食材偏好或别名") }
                        }
                        ingredient?.let { draft ->
                            IngredientEditor(current, draft, ::submit)
                            TextButton({ ingredient = null }) { Text("取消添加") }
                        }
                        listOf("工作日晚餐喜欢汤面", "点面时别放香菜").forEach { text ->
                            OutlinedButton(enabled = !busy, onClick = {
                                val now = System.currentTimeMillis()
                                val draft = MemoryGraphDraft(text, "settings-" + UUID.randomUUID(), now, ZoneId.systemDefault().id)
                                val decision = CoachMemoryGraph.resolve(current, draft, now)
                                val assertion = decision?.assertion
                                if (decision?.saveable == true && assertion != null) {
                                    preview = decision.message
                                    pending = CoachMemoryCommand(UUID.randomUUID().toString(), current.revision, "confirm_graph",
                                        draft = draft, graphOutcome = decision.outcome, graphTargets = assertion.targets, graphUntil = decision.until)
                                } else error = decision?.message ?: "请核对已有偏好。"
                            }) { Text(text) }
                        }
                    }
                    Text("尝试与反馈", style = MaterialTheme.typography.titleMedium)
                    Row {
                        Checkbox(current.mealLearning != null, enabled = current.enabled && !busy, onCheckedChange = {
                            submit(CoachMemoryCommand(UUID.randomUUID().toString(), current.revision, "meal_learning", enabled = it))
                        })
                        Text("在本机记录选餐反馈和比较点单方式")
                    }
                    Text("仅使用开启后确认的选餐和反馈。关闭后停止比较，再次开启重新积累。", style = MaterialTheme.typography.bodySmall)
                    current.mealDecision?.let { decision ->
                        if (current.mealTrial != null) TextButton(enabled = !busy, onClick = {
                            submit(CoachMemoryCommand(UUID.randomUUID().toString(), current.revision, "meal_skip", value = decision))
                        }) { Text("停止免备注优先尝试") }
                    }
                    val rows = current.records.filter { it.status == "active" }
                    if (rows.isEmpty()) Text("还没有保存记忆。可以先添加饮食偏好或近期安排。")
                    rows.forEach { row ->
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(row.key, style = MaterialTheme.typography.titleSmall)
                                Text(row.value)
                                val status = when {
                                    row.paused -> "暂停引用"
                                    row.until?.let { it <= System.currentTimeMillis() } == true -> "已到期"
                                    current.active(System.currentTimeMillis()).any { it.id == row.id } -> "可引用"
                                    else -> "当前未引用"
                                }
                                Text("${domainLabel(row.domain)} · ${if (row.kind == "phase") "近期安排" else "长期偏好"} · $status", style = MaterialTheme.typography.bodySmall)
                                Text("来源：${row.source} · ${Instant.ofEpochMilli(row.updatedAt).atZone(ZoneId.systemDefault()).toLocalDate()}", style = MaterialTheme.typography.bodySmall)
                                row.until?.let { until ->
                                    val zone = row.assertion?.zone?.let(ZoneId::of) ?: ZoneId.systemDefault()
                                    Text("适用至：${Instant.ofEpochMilli(until - 1).atZone(zone).toLocalDate()}（${zone.id}）")
                                }
                                Row {
                                    if (row.assertion == null) {
                                        TextButton(enabled = !busy, onClick = { editing = row; topic = row.key; value = row.value; phase = row.kind == "phase"; domain = row.domain; endDay = row.until?.let { Instant.ofEpochMilli(it - 1).atZone(ZoneId.systemDefault()).toLocalDate().toString() } ?: ""; editRevision = current.revision }) { Text("修改") }
                                    }
                                    TextButton(enabled = !busy, onClick = { submit(CoachMemoryCommand(UUID.randomUUID().toString(), current.revision, "pause", id = row.id, paused = !row.paused)) }) { Text(if(row.paused) "恢复" else "暂停") }
                                    TextButton(enabled = !busy, onClick = {
                                        preview = "忘记主题「${row.key}」的长期、近期及旧版本内容。停止发送此前聊天，历史仍可回看；独立档案和业务数据不会删除。"
                                        pending = CoachMemoryCommand(UUID.randomUUID().toString(), current.revision, "forget", id = row.id)
                                    }) { Text("忘记") }
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                    Text("对话确认的偏好可用「以后……」更正。也可以在这里暂停或忘记。", style = MaterialTheme.typography.bodySmall)
                    Text(if(editing == null) "添加信息" else "修改信息", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(topic, { topic = it.take(60) }, label = { Text("主题，例如：早餐习惯") }, enabled = !busy && editing == null, modifier = Modifier.fillMaxWidth())
                    Row {
                        Checkbox(phase, { phase = it }, enabled = !busy && editing == null)
                        Text("近期安排（不选则为长期偏好）")
                    }
                    Text("分类", style = MaterialTheme.typography.labelLarge)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("food" to "饮食", "fitness" to "运动", "routine" to "作息", "general" to "通用").forEach { (key, label) ->
                            FilterChip(selected = domain == key, onClick = { domain = key }, enabled = !busy && editing == null, label = { Text(label) })
                        }
                    }
                    OutlinedTextField(value, { value = it.take(400) }, label = { Text("内容，最多400字") }, enabled = !busy, modifier = Modifier.fillMaxWidth())
                    if(phase) OutlinedTextField(endDay, { endDay = it }, label = { Text("最后一天：YYYY-MM-DD") }, enabled = !busy, modifier = Modifier.fillMaxWidth())
                    Text("同主题近期安排临时覆盖长期偏好；同主题同类型的新内容替代原值。健康限制请在核心资料中核对。", style = MaterialTheme.typography.bodySmall)
                    Button(enabled = !busy && topic.isNotBlank() && value.isNotBlank(), onClick = {
                        try {
                            val until = if(phase) LocalDate.parse(endDay).plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() else null
                            val cmd = CoachMemoryCommand(UUID.randomUUID().toString(), editRevision, "save", id = editing?.id, key = topic, value = value, kind = if(phase) "phase" else "preference", until = until, domain = domain)
                            current.apply(cmd, System.currentTimeMillis()) // Validate before showing confirmation.
                            val old = rows.find { it.key == topic.trim().lowercase(java.util.Locale.ROOT) && it.kind == cmd.kind && it.domain == domain }
                            preview = "主题：$topic\n分类：${domainLabel(domain)}\n${old?.let { "原内容：${it.value}\n" } ?: ""}新内容：$value\n${if(phase) "适用至 $endDay" else "长期有效，可随时修改"}\n确认后用于后续相关对话。"
                            pending = cmd
                        } catch(e: Exception) { error = if(e is java.time.format.DateTimeParseException) "请输入有效日期，例如 2026-12-13。" else e.message ?: "请检查输入。" }
                    }) { Text(if(busy) "保存中…" else "预览并确认") }
                    TextButton(enabled = !busy, onClick = { editing = null; topic = ""; value = ""; phase = false; domain = "food"; endDay = ""; editRevision = current.revision; error = "" }) { Text("清空草稿 / 读取最新版本") }
                }
                if(error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = onDismiss, enabled = !busy) { Text("完成") }
            }
        }
    }
    pending?.let { command ->
        AlertDialog(onDismissRequest = { if(!busy) pending = null }, title = { Text(if(command.action == "forget") "确认忘记" else "确认保存") }, text = { Text(preview) }, confirmButton = { TextButton(enabled = !busy, onClick = { submit(command) }) { Text(if(busy) "保存中…" else "确认") } }, dismissButton = { TextButton(enabled = !busy, onClick = { pending = null }) { Text("返回") } })
    }
}

private fun domainLabel(domain: String) = when (domain) {
    "food" -> "饮食"
    "fitness" -> "运动"
    "routine" -> "作息"
    else -> "通用"
}

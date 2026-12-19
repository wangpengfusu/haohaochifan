package app.chompass.ui.home

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.chompass.data.*
import java.time.LocalDate
import app.chompass.models.CoachMemoryCommand
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun WeeklyReviewCard(
    prefs: PreferencesStore, history: PlanHistory, monday: LocalDate, today: LocalDate, selected: LocalDate,
) {
    val memory = remember(prefs) { CoachMemoryRepository(prefs) }
    val state by remember(memory) { memory.state }.collectAsState(initial = null)
    val review by produceState<WeeklyReview?>(null, history, monday, today, state?.revision) {
        value = null
        try { value = prefs.weeklyReview(history, monday, today) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { value = null }
    }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var message by remember(selected) { mutableStateOf("") }
    var confirm by remember(history.token) { mutableStateOf<LocalDate?>(null) }
    var travel by remember(history.token) { mutableStateOf(false) }
    fun save(block: suspend () -> Unit) {
        if (saving) return
        saving = true
        scope.launch {
            try { block(); message = "已更新" }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "保存失败，请重新核对安排和输入。" }
            finally { saving = false }
        }
    }
    val base = history.versions.lastOrNull { it.version.validTo == null }
    val plan = base?.plan
    val nextWeek = today.plusDays((8 - today.dayOfWeek.value).toLong())
    val done = selected.toString() in history.completed
    val session = history.training(selected).current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("周回顾 · $monday 起", style = MaterialTheme.typography.titleMedium)
            review?.let { r ->
                Text("记录 ${r.recorded} 天   ·   完整 ${r.complete}   部分 ${r.partial}   未知 ${r.unknown}   禁食 ${r.fasted}")
                Text(r.average?.let { "完整日均 $it kcal（${r.complete} 天）" } ?: "暂无完整记录")
                Text(if (r.due == 0) "暂无应练任务" else "已完成 ${r.finished}/${r.due}   ·   反馈 ${r.feedback} 次")
                val rest = r.outcomes.filterKeys { it != "完成" }
                if (rest.isNotEmpty()) Text(rest.entries.joinToString("   ") { "${it.key} ${it.value}" })
                if (r.missingPlan > 0) Text("${r.missingPlan} 天历史安排未知")
                if (r.recommendations > 0) Text("推荐后实吃 ${r.executed}/${r.recommendations} · 营养待补 ${r.pendingNutrition}")
                else Text("推荐后实吃 · 暂无数据")
                if (r.legacy > 0) Text("含 ${r.legacy} 次旧版菜名匹配")
                if (state?.enabled == true && state?.mealLearning != null) r.orderSummary?.let { Text(it) }
                val current = state
                val comparison = r.comparison
                if (current != null && today >= monday && today < monday.plusDays(7) && current.enabled) {
                    fun decide(action: String) = save {
                        val latest = prefs.weeklyReview(history, monday, today).comparison
                        require(latest == comparison)
                        memory.commit(CoachMemoryCommand(UUID.randomUUID().toString(), current.revision,
                            action, value = comparison?.key.orEmpty()))
                    }
                    if (current.mealLearning == null) {
                        TextButton(enabled = !saving, onClick = { decide("meal_learning") }) {
                            Text("开启本机选餐反馈与点单比较")
                        }
                    } else if (comparison != null) {
                        var details by remember(comparison) { mutableStateOf(false) }
                        if (comparison.rows.isEmpty()) Text("加班晚餐 · 暂无汤面点单记录")
                        else {
                            Text(comparison.summary)
                            TextButton(onClick = { details = !details }) { Text(if (details) "收起" else "看这几次记录") }
                            if (details) comparison.rows.forEach { row ->
                                val label = when (row.outcome) {
                                    "done" -> "照做"
                                    "miss" -> "未照做"
                                    "external" -> "门店原因"
                                    else -> "未知"
                                }
                                val reason = when (row.reason) {
                                    "ok" -> if (row.remove) "顺利" else "方便"
                                    "inconvenient" -> "不方便"
                                    "forgot" -> "忘了选"
                                    "kitchen" -> "选了但没改"
                                    "hard" -> "备注麻烦"
                                    "cost" -> "太贵"
                                    "sold" -> "卖完了"
                                    else -> null
                                }
                                val method = if (row.remove) "需备注" else "免备注"
                                Text(listOfNotNull(row.date.toString(), method, label, reason).joinToString(" · "))
                            }
                        }
                        if (comparison.available(current)) {
                            Text("下次加班晚餐，汤面优先免备注一次")
                            TextButton(enabled = !saving, onClick = { decide("meal_skip") }) { Text("撤回尝试") }
                        } else if (comparison.eligible && current.mealDecision != comparison.key) {
                            Text("你提过备注容易忘或太麻烦。下次加班先看直接能点的汤面？")
                            Row {
                                Button(enabled = !saving, onClick = { decide("meal_trial") }) { Text("试一次") }
                                TextButton(enabled = !saving, onClick = { decide("meal_skip") }) { Text("照旧") }
                            }
                        }
                    }
                }
            } ?: Text("暂无回顾数据")
            if (base?.version?.source == "welcome") {
                Text("体验计划 · 采用后开始统计应练次数")
                Button(enabled = !saving, onClick = { save { prefs.adoptWelcome(history) } }) { Text("采用当前安排") }
            } else if (plan != null && !plan.paused) {
                if (session != null && selected <= today) {
                    val row = history.feedback[selected.toString()]?.takeIf { it.id == session.id }
                    var reason by remember(selected, row) { mutableStateOf(row?.reason.orEmpty()) }
                    var minutes by remember(selected, row) { mutableStateOf(row?.minutes?.toString().orEmpty()) }
                    var outcome by remember(selected, row) { mutableStateOf(row?.outcome.orEmpty()) }
                    var fit by remember(selected, row) { mutableStateOf(row?.fit.orEmpty()) }
                    HorizontalDivider()
                    Text("$selected · ${if (done) "已完成" else row?.outcome?.ifBlank { null } ?: "未记录"}")
                    if (!done) Options(listOf("部分完成","主动休息","未练"), outcome) { outcome = it }
                    OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit).take(4) },
                        label = { Text("实际分钟数（选填）") }, singleLine = true)
                    OutlinedTextField(reason, { reason = it.take(140) }, label = { Text("原因（选填）") })
                    Options(listOf("合适","太累","太轻松"), fit) { fit = it }
                    OutlinedButton(enabled = !saving, onClick = { save {
                        prefs.recordFeedback(history, selected, outcome, reason, fit, minutes.toIntOrNull())
                    } }) { Text("保存这次反馈") }
                }
                val dates = (0L..13L).map { today.plusDays(it) }.filter {
                    val current = history.training(it).current
                    current != null && current.prescribedContent.sessionMinutes > 15 &&
                        it.toString() !in history.completed && history.feedback[it.toString()]?.outcome.isNullOrEmpty()
                }
                if (dates.isNotEmpty()) {
                    Text("只试一次 15 分钟 · 选训练日")
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        dates.forEach { date -> TextButton(onClick = { confirm = date }) { Text(date.toString()) } }
                    }
                }
                OutlinedButton(onClick = { travel = true }) { Text("下周出差 · 酒店徒手") }
                val target = confirm
                if (travel || target != null) {
                    val from = target ?: nextWeek
                    val through = if (travel) from.plusDays(6) else from
                    val title = if (travel) "酒店徒手" else "单次短版"
                    val parts = if (travel) "热身：3 分钟\n力量：徒手训练 14 分钟\n放松：3 分钟"
                        else "热身：3 分钟\n力量：原计划主练缩至 9 分钟\n放松：3 分钟"
                    val info = if (travel) "$from 至 $through，替换这周日程。周二、周四各 20 分钟。"
                        else "$from 仅这次调整为 15 分钟。"
                    AlertDialog(onDismissRequest = { travel = false; confirm = null },
                        title = { Text(title) }, text = { Text("$info\n$parts") },
                        confirmButton = { Button(enabled = !saving, onClick = {
                            val weekly = travel
                            travel = false
                            confirm = null
                            save {
                                prefs.updateFitnessPlan(plan, if (weekly) listOf(2, 4) else listOf(from.dayOfWeek.value),
                                    if (weekly) 20 else 15, title, "第1次｜$title\n$parts" +
                                        if (weekly) "\n第2次｜$title\n$parts" else "",
                                    through, history.token, from, if (weekly) null else checkNotNull(history.training(from).current).id)
                            }
                        }) { Text("确认调整") } },
                        dismissButton = { TextButton(onClick = { confirm = null; travel = false }) { Text("取消") } })
                }
            }
            if (message.isNotEmpty()) Text(message)
        }
    }
}

@Composable
private fun Options(values: List<String>, selected: String, select: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        values.forEach { label ->
            FilterChip(label == selected, { select(if (label == selected) "" else label) }, { Text(label) })
        }
    }
}

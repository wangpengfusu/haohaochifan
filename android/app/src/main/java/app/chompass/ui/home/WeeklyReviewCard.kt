package app.chompass.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.chompass.R
import app.chompass.data.*
import app.chompass.models.CoachMemoryCommand
import app.chompass.models.CoachMemoryState
import java.time.LocalDate
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val ink = Color(0xFF20382E)
private val green = Color(0xFF2C654C)
private val mint = Color(0xFFE4F2E5)
private val cream = Color(0xFFFFF4DD)
private val amber = Color(0xFF89581B)
private val neutral = Color(0xFFF4F6F2)
private val weekdays = "一二三四五六日"
private enum class ReviewPage(val title: Int) {
    Week(R.string.review_title), Training(R.string.review_training), Meals(R.string.review_food)
}

// Status codes are persisted in existing archives. Translate on display only.
private fun statusLabel(code: String) = when (code) {
    "完成" -> R.string.review_done
    "部分完成" -> R.string.review_part
    "主动休息" -> R.string.review_rest_day
    "未练" -> R.string.review_skipped
    "待训练" -> R.string.review_upcoming
    "合适" -> R.string.review_ok
    "太累" -> R.string.review_hard
    "太轻松" -> R.string.review_light
    "完整记录" -> R.string.coverage_complete
    "部分记录" -> R.string.coverage_partial
    "禁食" -> R.string.coverage_fasted
    "未记录" -> R.string.review_unlogged
    else -> R.string.coverage_unknown
}

@Composable
internal fun ReviewEntry(onReview: () -> Unit) {
    FilledTonalButton(
        onClick = onReview,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = mint, contentColor = green),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Icon(Icons.Outlined.BarChart, null, Modifier.size(17.dp))
        Text(" " + LocalResources.current.getString(R.string.review_title) + " ›", fontWeight = FontWeight.SemiBold)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WeeklyReviewSheet(
    prefs: PreferencesStore, history: PlanHistory, monday: LocalDate, today: LocalDate,
    onDismiss: () -> Unit, onIntake: () -> Unit,
) {
    val res = LocalResources.current
    val memory = remember(prefs) { CoachMemoryRepository(prefs) }
    val state by remember(memory) { memory.state }.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val sessions = remember(history, monday, today) { history.reviewSessions(monday, today) }
    val currentWeek = today in monday..monday.plusDays(6)
    val base = history.versions.lastOrNull { it.version.validTo == null }
    val welcome = base?.version?.source == "welcome"
    val editable = !welcome && base?.plan?.paused == false
    var page by remember(monday) { mutableStateOf(ReviewPage.Week) }
    var editing by remember(monday, history.token) { mutableStateOf<ReviewSession?>(null) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var review by remember(monday, history, state?.revision, retry) { mutableStateOf<WeeklyReview?>(null) }
    LaunchedEffect(history, monday, today, state?.revision, retry) {
        failed = false
        try {
            review = prefs.weeklyReview(history, monday, today)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    fun save(block: suspend () -> Unit) {
        if (saving) return
        saving = true
        message = ""
        scope.launch {
            try {
                block()
                editing = null
                message = res.getString(R.string.review_saved)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = res.getString(R.string.review_save_error)
            } finally {
                saving = false
            }
        }
    }
    fun back() {
        if (saving) return
        message = ""
        when {
            editing != null -> editing = null
            page != ReviewPage.Week -> page = ReviewPage.Week
            else -> onDismiss()
        }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { !saving || it != SheetValue.Hidden })
    ModalBottomSheet(
        onDismissRequest = { if (!saving) onDismiss() }, sheetState = sheetState,
        containerColor = if (page == ReviewPage.Week && editing == null) Color(0xFFE3F2E7) else MaterialTheme.colorScheme.surface,
    ) {
        val entry = editing
        val overview = entry == null && page == ReviewPage.Week
        val end = monday.plusDays(6)
        val locale = res.configuration.locales[0]
        val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale)
        val period = monday.format(formatter) + " – " + end.format(formatter) +
            if (currentWeek) " · " + today.dayOfWeek.getDisplayName(TextStyle.SHORT, locale) else ""
        BackHandler(enabled = !overview || saving) { back() }
        val background = if (overview) Modifier.background(
            Brush.verticalGradient(listOf(Color(0xFFE3F2E7), Color(0xFFF6F8F3))),
        ) else Modifier
        Column(Modifier.fillMaxWidth().then(background).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!overview) IconButton(onClick = ::back, enabled = !saving) {
                    Icon(Icons.Outlined.ChevronLeft, res.getString(R.string.review_back))
                }
                Column(Modifier.weight(1f)) {
                    Text(entry?.title(res) ?: res.getString(page.title), style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold, color = if (overview) ink else Color.Unspecified)
                    Text(entry?.let { "${it.weekday(res)} · ${it.day}" } ?: period, style = MaterialTheme.typography.labelSmall,
                        color = if (overview) green else Color.Unspecified)
                }
                if (overview) Box(Modifier.size(76.dp, 68.dp), contentAlignment = Alignment.TopCenter) {
                    Image(painterResource(R.drawable.luli_mascot), null, Modifier.size(76.dp, 60.dp))
                    Icon(Icons.Outlined.AutoStories, null, Modifier.align(Alignment.BottomCenter)
                        .background(Color(0xFFFFFAEB), RoundedCornerShape(8.dp)).size(28.dp, 21.dp), tint = green)
                }
                IconButton(onClick = onDismiss, enabled = !saving) {
                    Icon(Icons.Outlined.Close, res.getString(R.string.action_close), tint = if (overview) green else LocalContentColor.current)
                }
            }
            key(page, entry?.day) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val r = review
                    if (message.isNotEmpty()) Text(message, color = if (overview) green else Color.Unspecified)
                    when {
                        entry != null -> FeedbackEditor(entry, saving) { outcome, reason, fit, minutes, done ->
                            save { prefs.recordFeedback(history, entry.day, outcome, reason, fit, minutes, done) }
                        }
                        page == ReviewPage.Week -> {
                            val recovery = currentWeek && history.training(today).scheduled == false && editable
                            val note = trainingNote(LocalResources.current, sessions, currentWeek, recovery)
                            Surface(color = Color(0xFFFFF9E9), contentColor = Color(0xFF424C35), shape = RoundedCornerShape(18.dp)) {
                                Column(Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(note.title, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                                        Text("Luli ♡", color = Color(0xFF98582B), fontWeight = FontWeight.SemiBold)
                                    }
                                    Text(note.message, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            TrainingDigest(sessions, editable, onEdit = { editing = it; message = "" },
                                onDetails = { page = ReviewPage.Training; message = "" })
                            if (welcome) Button(enabled = !saving, onClick = { save { prefs.adoptWelcome(history) } }) {
                                Text(res.getString(R.string.review_adopt))
                            }
                            if (r != null) FoodDigest(r) { page = ReviewPage.Meals; message = "" }
                        }
                        page == ReviewPage.Training -> {
                            if (sessions.isEmpty()) Text(res.getString(R.string.review_none_scheduled))
                            sessions.forEach { item ->
                                val canEdit = editable && item.day <= today
                                val duration = item.feedback?.minutes?.let { res.getString(R.string.review_actual, it) }
                                    ?: res.getString(R.string.review_prescribed, item.session.prescribedContent.sessionMinutes)
                                ListItem(
                                    headlineContent = { Text("${item.weekday(res)}　${item.title(res)}") },
                                    supportingContent = { Text("${item.day} · $duration") },
                                    trailingContent = { Text(res.getString(statusLabel(item.status)) + if (canEdit) " ›" else "") },
                                    modifier = Modifier.clickable(enabled = canEdit) { editing = item; message = "" },
                                )
                            }
                            if (r != null) {
                                Text(res.getString(R.string.review_total, r.finished, r.feedback))
                                if (r.missingPlan > 0) Text(res.getString(R.string.review_unknown, r.missingPlan))
                            }
                        }
                        r != null -> {
                            MealDetails(r, state, currentWeek, saving) { action ->
                                val current = state ?: return@MealDetails
                                save {
                                    val latest = prefs.weeklyReview(history, monday, today).comparison
                                    require(latest == r.comparison)
                                    memory.commit(CoachMemoryCommand(UUID.randomUUID().toString(), current.revision,
                                        action, value = r.comparison?.key.orEmpty()))
                                }
                            }
                            if (currentWeek) Button(onClick = onIntake, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
                                Text(res.getString(R.string.review_today))
                            }
                        }
                    }
                    if (r == null && entry == null) {
                        if (failed) TextButton(onClick = { retry++ }) { Text(res.getString(R.string.review_retry)) }
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun MealDetails(
    r: WeeklyReview, state: CoachMemoryState?, currentWeek: Boolean, saving: Boolean, decide: (String) -> Unit,
) {
    val res = LocalResources.current
    Text(res.getString(R.string.review_counts, r.complete, r.partial))
    Text(res.getString(R.string.review_unknown_days, r.unknown, r.fasted))
    Text(r.average?.let { res.getString(R.string.review_average, it, r.complete) } ?: res.getString(R.string.review_incomplete))
    HorizontalDivider()
    if (r.recommendations > 0) Text(res.getString(R.string.review_eaten, r.executed, r.recommendations, r.pendingNutrition))
    else Text(res.getString(R.string.review_no_data))
    if (r.legacy > 0) Text(res.getString(R.string.review_legacy, r.legacy))
    if (state?.enabled == true && state?.mealLearning != null) r.orderSummary?.let {
        Text(res.getString(R.string.review_orders, it.selected, it.shown, it.changed, it.notes, it.followed, it.unknown))
    }
    val current = state
    val comparison = r.comparison
    if (current != null && currentWeek && current.enabled) {
        if (current.mealLearning == null) {
            TextButton(enabled = !saving, onClick = { decide("meal_learning") }) {
                Text(res.getString(R.string.review_local))
            }
        } else if (comparison != null) {
            var details by remember(comparison) { mutableStateOf(false) }
            if (comparison.rows.isEmpty()) Text(res.getString(R.string.review_soup_empty))
            else {
                Text(res.getString(R.string.review_noodles, comparison.directRatio, comparison.modifyRatio,
                    comparison.unknown, comparison.external))
                TextButton(onClick = { details = !details }) { Text(if (details) res.getString(R.string.review_collapse) else res.getString(R.string.review_history)) }
                if (details) comparison.rows.forEach { row ->
                    val label = when (row.outcome) {
                        "done" -> res.getString(R.string.review_followed)
                        "miss" -> res.getString(R.string.review_not_followed)
                        "external" -> res.getString(R.string.review_external)
                        else -> res.getString(R.string.coverage_unknown)
                    }
                    val reason = when (row.reason) {
                        "ok" -> if (row.remove) res.getString(R.string.review_smooth) else res.getString(R.string.review_convenient)
                        "inconvenient" -> res.getString(R.string.review_hassle)
                        "forgot" -> res.getString(R.string.review_forgot)
                        "kitchen" -> res.getString(R.string.review_kitchen)
                        "hard" -> res.getString(R.string.review_note_hard)
                        "cost" -> res.getString(R.string.review_cost)
                        "sold" -> res.getString(R.string.review_sold)
                        else -> null
                    }
                    val method = if (row.remove) res.getString(R.string.review_needs_note) else res.getString(R.string.review_no_note)
                    Text(listOfNotNull(row.date.toString(), method, label, reason).joinToString(" · "))
                }
            }
            if (comparison.available(current)) {
                Text(res.getString(R.string.review_trial_now))
                TextButton(enabled = !saving, onClick = { decide("meal_skip") }) { Text(res.getString(R.string.review_trial_cancel)) }
            } else if (comparison.eligible && current.mealDecision != comparison.key) {
                Text(res.getString(R.string.review_trial_prompt))
                Row {
                    Button(enabled = !saving, onClick = { decide("meal_trial") }) { Text(res.getString(R.string.review_trial)) }
                    TextButton(enabled = !saving, onClick = { decide("meal_skip") }) { Text(res.getString(R.string.review_keep)) }
                }
            }
        }
    }
}

@Composable
private fun TrainingDigest(
    sessions: List<ReviewSession>, editable: Boolean, onEdit: (ReviewSession) -> Unit, onDetails: () -> Unit,
) {
    val res = LocalResources.current
    val done = sessions.count { it.status == "完成" }
    val missing = sessions.count { it.status == "未记录" }
    val others = sessions.filter { it.status != "完成" }
    val note = when {
        sessions.isEmpty() -> res.getString(R.string.review_no_tasks)
        missing > 0 -> res.getString(R.string.review_missing, missing)
        others.isEmpty() -> res.getString(R.string.review_finished)
        others.size == 1 -> "${others.first().weekday(res)} · ${res.getString(statusLabel(others.first().status))}"
        else -> others.groupingBy { it.status }.eachCount().entries.joinToString(" · ") { "${res.getString(statusLabel(it.key))} ${it.value}" }
    }
    Digest(true, res.getString(R.string.review_progress), "$done / ${sessions.size}", note, if (missing > 0 && editable) res.getString(R.string.review_add) else res.getString(R.string.review_training), onDetails) {
        sessions.chunked(4).forEach { group ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                group.forEach { item ->
                    val color = when (item.status) {
                        "完成", "未记录" -> mint
                        "部分完成" -> cream
                        else -> neutral
                    }
                    val mark = when (item.status) {
                        "完成" -> "✓"
                        "未记录" -> "◌"
                        "部分完成" -> "◐"
                        "待训练" -> "○"
                        else -> "–"
                    }
                    Surface(onClick = { onEdit(item) }, enabled = editable && item.status != "待训练",
                        modifier = Modifier.weight(1f).semantics { contentDescription = "${item.weekday(res)}，${res.getString(statusLabel(item.status))}" },
                        shape = RoundedCornerShape(12.dp), color = color,
                        contentColor = if (color == cream) amber else green) {
                        Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                            Text("$mark ${item.weekday(res)}", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FoodDigest(r: WeeklyReview, onDetails: () -> Unit) {
    val res = LocalResources.current
    val days = DayOfWeek.values().map { it.getDisplayName(TextStyle.SHORT, res.configuration.locales[0]) }
    val partial = r.foodDays.indexOf("部分记录")
    val hint = when {
        r.complete == 0 && r.partial == 1 -> res.getString(R.string.review_partial, days[partial])
        r.complete + r.partial == 0 -> if (r.fasted > 0) res.getString(R.string.review_fasted, r.fasted) else res.getString(R.string.review_empty)
        else -> res.getString(R.string.review_counts, r.complete, r.partial)
    }
    Digest(false, res.getString(R.string.review_logged), res.getString(R.string.review_days, r.recorded), hint, res.getString(R.string.review_food), onDetails) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            days.forEachIndexed { index, label ->
                val status = r.foodDays.getOrNull(index)
                val bg = when (status) { "完整记录" -> mint; "部分记录" -> cream; else -> neutral }
                val symbol = when (status) { "完整记录" -> "✓"; "部分记录" -> "◐"; "禁食" -> "–"; null -> ""; else -> "·" }
                Column(Modifier.weight(1f).background(bg, RoundedCornerShape(9.dp)).padding(vertical = 6.dp)
                    .semantics { contentDescription = label + " · " + res.getString(statusLabel(status.orEmpty())) },
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(label, style = MaterialTheme.typography.labelMedium)
                    Text(symbol, color = if (bg == cream) amber else green)
                }
            }
        }
    }
}

@Composable
private fun Digest(
    training: Boolean, title: String, count: String, hint: String, action: String, open: () -> Unit, content: @Composable () -> Unit,
) {
    Surface(onClick = open, color = Color.White, contentColor = ink, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (training) Icons.Outlined.FitnessCenter else Icons.Outlined.RamenDining, null,
                    Modifier.background(if (training) mint else cream, RoundedCornerShape(10.dp)).padding(6.dp).size(18.dp),
                    tint = if (training) green else amber)
                Text("  $title", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                Text(count, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            content()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(hint, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Text("$action ›", color = green, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun FeedbackEditor(
    entry: ReviewSession, saving: Boolean,
    onSave: (String, String, String, Int?, Boolean) -> Unit,
) {
    val res = LocalResources.current
    var status by remember { mutableStateOf(entry.status) }
    var minutes by remember { mutableStateOf(entry.feedback?.minutes?.toString().orEmpty()) }
    var reason by remember { mutableStateOf(entry.feedback?.reason.orEmpty()) }
    var fit by remember { mutableStateOf(entry.feedback?.fit.orEmpty()) }
    Text(res.getString(R.string.review_feel), fontWeight = FontWeight.Bold)
    listOf("完成", "部分完成", "主动休息", "未练").chunked(2).forEach { pair ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pair.forEach { value ->
                FilterChip(selected = status == value, onClick = { status = value },
                    label = { Text(res.getString(statusLabel(value))) }, modifier = Modifier.weight(1f))
            }
        }
    }
    val trained = status == "完成" || status == "部分完成"
    if (trained) {
        Text(res.getString(R.string.review_effort))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("合适", "太累", "太轻松").forEach { value ->
                FilterChip(selected = fit == value, onClick = { fit = if (fit == value) "" else value },
                    label = { Text(res.getString(statusLabel(value))) })
            }
        }
        OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit).take(4) }, modifier = Modifier.fillMaxWidth(),
            isError = minutes.isNotEmpty() && minutes.toIntOrNull() !in 1..1440,
            label = { Text(res.getString(R.string.review_minutes)) }, singleLine = true)
    }
    OutlinedTextField(reason, { reason = it.take(140) }, modifier = Modifier.fillMaxWidth(), label = { Text(res.getString(R.string.review_reason)) })
    Button(onClick = {
        onSave(if (status == "完成") "" else status, reason, if (trained) fit else "",
            if (trained) minutes.toIntOrNull() else null, status == "完成")
    }, enabled = !saving && status != "未记录" && (!trained || minutes.isEmpty() || minutes.toIntOrNull() in 1..1440),
        modifier = Modifier.fillMaxWidth()) { Text(res.getString(R.string.review_save)) }
    val saved = entry.feedback
    if (entry.status != "未记录" || saved?.minutes != null || !saved?.fit.isNullOrEmpty() || !saved?.reason.isNullOrEmpty()) {
        TextButton(enabled = !saving, onClick = { onSave("", "", "", null, false) }) { Text(res.getString(R.string.review_clear)) }
    }
}

@Composable
internal fun QuickTrainingChanges(
    history: PlanHistory, today: LocalDate, saving: Boolean,
    onConfirm: (List<Int>, Int, String, String, LocalDate, LocalDate, String?) -> Unit,
) {
    val nextWeek = today.plusDays((8 - today.dayOfWeek.value).toLong())
    var confirm by remember(history.token) { mutableStateOf<LocalDate?>(null) }
    var travel by remember(history.token) { mutableStateOf(false) }
    val dates = (0L..13L).map { today.plusDays(it) }.filter {
        val current = history.training(it).current
        current != null && current.prescribedContent.sessionMinutes > 15 &&
            it.toString() !in history.completed && history.feedback[it.toString()]?.outcome.isNullOrEmpty()
    }
    if (dates.isNotEmpty()) {
        var expanded by remember { mutableStateOf(false) }
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "收起可调整日期" else "单次缩短至 15 分钟 · 选训练日")
        }
        if (expanded) dates.chunked(3).forEach { group ->
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                group.forEach { date ->
                    OutlinedButton(onClick = { confirm = date }, enabled = !saving,
                        contentPadding = PaddingValues(5.dp), modifier = Modifier.weight(1f)) {
                        Text("周${weekdays[date.dayOfWeek.value - 1]} ${date.monthValue}/${date.dayOfMonth}")
                    }
                }
            }
        }
    }
    OutlinedButton(onClick = { travel = true }, enabled = !saving) { Text("下周出差 · 酒店徒手") }
    HorizontalDivider()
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
                onConfirm(if (weekly) listOf(2, 4) else listOf(from.dayOfWeek.value),
                        if (weekly) 20 else 15, title, "第1次｜$title\n$parts" +
                            if (weekly) "\n第2次｜$title\n$parts" else "",
                        through, from, if (weekly) null else checkNotNull(history.training(from).current).id)
            }) { Text("确认调整") } },
            dismissButton = { TextButton(onClick = { confirm = null; travel = false }) { Text("取消") } })
    }
}

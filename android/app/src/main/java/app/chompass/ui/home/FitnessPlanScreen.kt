package app.chompass.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.chompass.AppContainer
import app.chompass.R
import app.chompass.data.PlanHistory
import app.chompass.data.adoptWelcome
import app.chompass.data.planHistory
import app.chompass.data.updateFitnessPlan
import app.chompass.data.setFitnessCompleted
import app.chompass.data.Workout
import app.chompass.data.workout
import app.chompass.models.FitnessPlan
import app.chompass.ui.coach.CoachRequests
import app.chompass.ui.navigation.BottomNavScrollPadding
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val weekdays = (1..7).toList()
private val planGreen = Color(0xFF294D3B)
private val planCream = Color(0xFFFFFCF0)
private val sectionKeys = listOf("热身", "力量", "放松")
private val sectionLabels = listOf(R.string.fitness_warmup, R.string.fitness_strength, R.string.fitness_cooldown)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FitnessPlanScreen(
    container: AppContainer,
    onChat: () -> Unit,
    onSettings: () -> Unit = {},
    onProgress: () -> Unit = {},
    onWatchSettings: () -> Unit = {},
    onIntake: () -> Unit = {},
) {
    val history by container.prefs.planHistory.collectAsState(initial = PlanHistory())
    val baseline = history.versions.lastOrNull { it.version.validTo == null }
    val savedPlan = baseline?.plan
    val welcome = baseline?.version?.source == "welcome"
    val completed = history.completed.keys
    val scope = rememberCoroutineScope()
    val calendar = remember { BringIntoViewRequester() }
    val today = LocalDate.now()
    val thisMonday = today.minusDays((today.dayOfWeek.value - 1).toLong())
    var selectedKey by rememberSaveable(today.toString()) { mutableStateOf(today.toString()) }
    val selected = LocalDate.parse(selectedKey)
    val monday = selected.minusDays((selected.dayOfWeek.value - 1).toLong())
    var editorPlan by remember { mutableStateOf<FitnessPlan?>(null) }
    var editorToken by remember { mutableStateOf("") }
    var reviewOpen by rememberSaveable { mutableStateOf(false) }
    var actionsOpen by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun discuss(prompt: String) = CoachRequests.open(prompt, onChat)
    fun showEditor() {
        error = false
        editorToken = history.token
        editorPlan = savedPlan
    }
    fun selectWeek(delta: Long) {
        val next = selected.plusWeeks(delta)
        selectedKey = if (next >= thisMonday) today.toString() else next.toString()
    }
    fun save(action: suspend () -> Unit, onSuccess: () -> Unit) {
        if (saving) return
        saving = true
        error = false
        scope.launch {
            try {
                action()
                onSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = true
            } finally {
                saving = false
            }
        }
    }

    val plan = history.on(today)?.normalized()
    val selectedPlan = history.on(selected, preserveCompletion = true)?.normalized()
    val workout = selectedPlan?.instructions?.workout(selectedPlan.trainingDays.indexOf(selected.dayOfWeek.value) + 1)
    val temporaryEnd = history.temporaryOn(today)?.version?.validTo?.let { LocalDate.parse(it).minusDays(1) }
    val selectedDone = selectedKey in completed
    Box(
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier.widthIn(max = 650.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp).padding(top = 14.dp, bottom = BottomNavScrollPadding),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.fitness_page_title),
                    Modifier.weight(1f), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall,
                )
                if (plan != null) OutlinedButton(onClick = ::showEditor) { Text(stringResource(R.string.fitness_plan_edit)) }
            }
            if (plan == null) {
                EmptyFitnessPlanCard(onReview = { reviewOpen = true }) { discuss("请根据我们聊过的信息，和我一起制定完整的饮食与训练计划。") }
            } else {
                PlanOverview(
                    plan, onCalendar = { scope.launch { calendar.bringIntoView() } }, onDuration = ::showEditor,
                    preview = welcome && temporaryEnd == null, saving = saving,
                    onAdopt = { save({ container.prefs.adoptWelcome(history) }, { selectedKey = today.toString() }) },
                )
                if (welcome && error && editorPlan == null) SaveError()
                if (temporaryEnd != null) Text(stringResource(R.string.fitness_temp_until, temporaryEnd))
                TrainingWeek(
                    plan = plan, history = history, monday = monday, thisMonday = thisMonday, today = today, selected = selected,
                    completed = completed, workout = workout, onSelect = { selectedKey = it.toString() },
                    onPrevious = { selectWeek(-1) }, onNext = { selectWeek(1) },
                    onReview = { reviewOpen = true },
                    onOpen = { error = false; actionsOpen = true },
                    onPause = {
                        discuss(if (plan.paused) "我想恢复当前训练计划，请保留饮食目标和安排，生成待确认草案。"
                        else "我想暂停训练，请保留已有饮食目标和训练内容，生成待确认草案。")
                    },
                    modifier = Modifier.bringIntoViewRequester(calendar),
                )
            }
            FitnessProfileCard(
                container, today, thisMonday,
                onUpdate = { discuss("我想补充或更新个人信息，请用资料卡引导我。") },
                onProgress = onProgress, onSettings = onSettings, onWatchSettings = onWatchSettings,
            )
        }
    }

    if (reviewOpen) {
        WeeklyReviewSheet(container.prefs, history, monday, today,
            onDismiss = { reviewOpen = false },
            onIntake = { reviewOpen = false; onIntake() })
    }
    editorPlan?.let { expected ->
        ModalBottomSheet(onDismissRequest = { if (!saving) editorPlan = null }) {
            FitnessRhythmEditor(
                expected.normalized(), saving, error, temporaryEnd,
                onSave = { days, minutes, title, instructions, through ->
                    save(
                        { container.prefs.updateFitnessPlan(expected, days, minutes, title, instructions, through, editorToken) },
                        { editorPlan = null },
                    )
                },
                quickChanges = {
                    if (!expected.paused && !welcome) {
                        QuickTrainingChanges(history, today, saving) { days, minutes, title, instructions, through, from, sessionId ->
                            save(
                                { container.prefs.updateFitnessPlan(expected, days, minutes, title, instructions, through,
                                    editorToken, from, sessionId) },
                                { editorPlan = null },
                            )
                        }
                    }
                },
                onEditContent = {
                    editorPlan = null
                    discuss("我想调整当前饮食与训练计划，先问问我想改哪里，最后给我一份完整草案确认。")
                },
            )
        }
    }

    if (actionsOpen && plan != null) {
        ModalBottomSheet(onDismissRequest = { if (!saving) actionsOpen = false }) {
            WorkoutDetails(
                title = workout?.title ?: stringResource(R.string.fitness_plan_training),
                content = selectedPlan?.instructions.orEmpty(), workout = workout, done = selectedDone, canRecord = selected <= today,
                saving = saving, error = error,
                onComplete = {
                    val day = selectedKey
                    val token = history.token
                    save({ container.prefs.setFitnessCompleted(day, !selectedDone, token) }, { actionsOpen = false })
                },
            )
        }
    }
}

@Composable
private fun PlanOverview(
    plan: FitnessPlan,
    onCalendar: () -> Unit,
    onDuration: () -> Unit,
    preview: Boolean,
    saving: Boolean,
    onAdopt: () -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        Modifier.fillMaxWidth().clip(shape)
            .background(Brush.horizontalGradient(listOf(Color(0xFF20392F), Color(0xFF355743))))
            .padding(14.dp),
    ) {
        Image(painterResource(R.drawable.luli_mascot), null, Modifier.align(Alignment.TopEnd).size(91.dp, 70.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(if (preview) R.string.starter_pending else R.string.fitness_current_plan),
                color = Color(0xFFF0D097), style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.fillMaxWidth(.72f),
            )
            Text(
                plan.title.ifBlank { stringResource(R.string.fitness_page_title) }, color = planCream,
                modifier = Modifier.fillMaxWidth(.72f).heightIn(min = 32.dp),
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            )
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(Color(0xD91B322A)),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OverviewMetric(
                    Modifier.weight(1f), stringResource(R.string.fitness_days_value, plan.trainingDays.size),
                    stringResource(R.string.fitness_frequency_label), onCalendar,
                )
                OverviewMetric(
                    Modifier.weight(1f), stringResource(R.string.fitness_plan_minutes, plan.sessionMinutes),
                    stringResource(R.string.fitness_plan_duration_label), onDuration,
                )
            }
            if (preview) {
                val locale = LocalConfiguration.current.locales[0]
                val days = plan.trainingDays.joinToString(" · ") {
                    java.time.DayOfWeek.of(it).getDisplayName(java.time.format.TextStyle.SHORT, locale)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(days, Modifier.weight(1f), color = planCream, style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = onAdopt, enabled = !saving) { Text(stringResource(R.string.starter_adopt)) }
                }
            }
        }
    }
}

@Composable
private fun OverviewMetric(modifier: Modifier, value: String, label: String, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier, color = Color.Transparent, contentColor = planCream) {
        Column(Modifier.padding(10.dp)) {
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                Text("›", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun TrainingWeek(
    plan: FitnessPlan,
    history: PlanHistory,
    monday: LocalDate,
    thisMonday: LocalDate,
    today: LocalDate,
    selected: LocalDate,
    completed: Set<String>,
    workout: Workout?,
    onSelect: (LocalDate) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onReview: () -> Unit,
    onOpen: () -> Unit,
    onPause: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dates = weekdays.map { monday.plusDays((it - 1).toLong()) }
    val schedule = dates.associateWith { history.training(it) }
    fun isPlanned(date: LocalDate) = schedule[date]?.current != null && schedule[date]?.prescription?.version?.source != "welcome"
    fun isPreview(date: LocalDate) = schedule[date]?.current != null && schedule[date]?.prescription?.version?.source == "welcome"
    val preview = isPreview(selected)
    val done = dates.count { isPlanned(it) && it.toString() in completed }
    val total = dates.count { isPlanned(it) }
    val selectedPlan = schedule[selected]?.prescription?.plan
    val dateFormat = DateTimeFormatter.ofPattern("MMM d", LocalConfiguration.current.locales[0])
    val isDone = selected.toString() in completed
    val training = isPlanned(selected) || isDone
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(19.dp)) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(when {
                        monday != thisMonday -> R.string.fitness_history
                        plan.paused -> R.string.fitness_paused
                        else -> R.string.fitness_plan_this_week
                    }),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                )
                ReviewEntry(onReview)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val previous = stringResource(R.string.fitness_previous_week)
                val next = stringResource(R.string.fitness_next_week)
                IconButton(onClick = onPrevious, modifier = Modifier.size(34.dp).semantics { contentDescription = previous }) { Text("‹") }
                Text("${monday.format(dateFormat)} – ${dates.last().format(dateFormat)}", style = MaterialTheme.typography.labelSmall)
                IconButton(onClick = onNext, enabled = monday < thisMonday, modifier = Modifier.size(34.dp).semantics { contentDescription = next }) { Text("›") }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val previewWeek = total == 0 && schedule.values.any { it.prescription?.version?.source == "welcome" }
                    val progress = when {
                        previewWeek -> stringResource(R.string.starter_preview)
                        schedule.values.all { it.scheduled == null } -> stringResource(R.string.fitness_unknown)
                        else -> stringResource(R.string.fitness_week_progress, done, total)
                    }
                    Text(progress, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    if (total > 0) LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.size(45.dp, 4.dp))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                dates.forEach { date ->
                    val trained = date.toString() in completed
                    val focused = date == selected
                    val planned = isPlanned(date) || isPreview(date)
                    val pastBadge = trained && date < today
                    val badge = when {
                        pastBadge -> stringResource(R.string.fitness_trained)
                        date == today -> stringResource(if (trained) R.string.fitness_done else R.string.fitness_today)
                        planned -> "•"
                        schedule[date]?.scheduled == null -> "–"
                        else -> " "
                    }
                    val status = when {
                        trained -> R.string.fitness_done
                        schedule[date]?.scheduled == null -> R.string.fitness_unknown
                        isPreview(date) -> R.string.starter_preview
                        planned -> R.string.fitness_plan_training
                        else -> R.string.fitness_plan_rest
                    }
                    val spoken = "${date.format(dateFormat)}, ${stringResource(status)}"
                    val foreground = if (focused) planCream else MaterialTheme.colorScheme.onSurface
                    val background = when {
                        focused -> planGreen
                        planned || trained -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerLow
                    }
                    val shape = RoundedCornerShape(10.dp)
                    Column(
                        Modifier.weight(1f).heightIn(min = 64.dp).clip(shape).background(background)
                            .selectable(selected = focused, role = Role.Button, onClick = { onSelect(date) })
                            .semantics { contentDescription = spoken }.padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(stringResource(dayLabel(date.dayOfWeek.value)), color = foreground, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        Text(date.dayOfMonth.toString(), color = foreground, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Surface(
                            shape = RoundedCornerShape(4.dp), color = if (pastBadge) Color(0xFFDBE9D5) else Color.Transparent,
                            contentColor = if (pastBadge) Color(0xFF315238) else foreground,
                        ) {
                            Text(badge, style = MaterialTheme.typography.labelSmall.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize * .74),
                                maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
            Text(
                stringResource(R.string.fitness_calendar_legend),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
            )
            Surface(shape = RoundedCornerShape(15.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(9.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                when {
                                    selectedPlan == null -> stringResource(R.string.fitness_unknown)
                                    preview -> stringResource(if (selected == today) R.string.starter_today else R.string.starter_preview)
                                    training -> workout?.title ?: stringResource(R.string.fitness_plan_training)
                                    else -> stringResource(R.string.fitness_plan_rest)
                                },
                                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                            )
                            if ((training || preview) && selectedPlan != null) Text(
                                stringResource(R.string.fitness_plan_minutes, selectedPlan.sessionMinutes) +
                                    if (isDone) " · " + stringResource(R.string.fitness_done) else "",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (training) Button(onClick = onOpen) { Text(stringResource(R.string.fitness_view_actions)) }
                    }
                    if (selectedPlan != null) LuliTip(if (training || preview) workout?.sections?.get("提示").orEmpty().ifBlank { stringResource(R.string.fitness_training_tip) }
                        else stringResource(R.string.fitness_rest_tip))
                }
            }
            TextButton(onClick = onPause, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(if (plan.paused) R.string.fitness_resume else R.string.fitness_pause))
            }
        }
    }
}

@Composable
private fun FitnessRhythmEditor(
    plan: FitnessPlan,
    saving: Boolean,
    error: Boolean,
    temporaryEnd: LocalDate?,
    onSave: (List<Int>, Int, String, String, LocalDate?) -> Unit,
    quickChanges: @Composable () -> Unit,
    onEditContent: () -> Unit,
) {
    var days by remember(plan) { mutableStateOf(plan.trainingDays.toSet()) }
    var minutes by remember(plan) { mutableStateOf(plan.sessionMinutes) }
    var title by remember(plan) { mutableStateOf(plan.title) }
    var instructions by remember(plan) { mutableStateOf(plan.instructions) }
    var through by remember(plan) { mutableStateOf<LocalDate?>(null) }
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Text(stringResource(R.string.fitness_plan_editor_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        quickChanges()
        Text(stringResource(R.string.fitness_plan_days_label))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            weekdays.forEach { day ->
                val checked = day in days
                val shape = RoundedCornerShape(9.dp)
                Box(
                    Modifier.weight(1f).heightIn(min = 44.dp).clip(shape)
                        .background(if (checked) planGreen else MaterialTheme.colorScheme.surfaceContainer)
                        .selectable(checked, enabled = !saving, role = Role.Checkbox, onClick = {
                            days = if (checked) days - day else days + day
                        }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(dayLabel(day)), color = if (checked) planCream else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Text(stringResource(R.string.fitness_plan_duration_label) + " · " + stringResource(R.string.fitness_plan_minutes, minutes))
        Slider(minutes.toFloat(), { minutes = it.roundToInt() }, valueRange = 10f..180f, enabled = !saving)
        OutlinedTextField(
            value = title,
            onValueChange = { if (it.length <= 100) title = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.fitness_title_label)) },
            singleLine = true,
            enabled = !saving,
        )
        OutlinedTextField(
            value = instructions,
            onValueChange = { if (it.length <= 5000) instructions = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.fitness_instructions_label)) },
            minLines = 3,
            maxLines = 6,
            enabled = !saving,
        )
        TextButton(onClick = {
            val now = LocalDate.now()
            val end = through ?: temporaryEnd ?: now
            android.app.DatePickerDialog(context, { _, year, month, day ->
                through = LocalDate.of(year, month + 1, day)
            }, end.year, end.monthValue - 1, end.dayOfMonth).apply {
                datePicker.minDate = now.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            }.show()
        }, enabled = !saving) {
            Text(through?.let { stringResource(R.string.fitness_temp_until, it) }
                ?: stringResource(R.string.fitness_temp_choose))
        }
        if (through != null) {
            if (temporaryEnd != null) Text(stringResource(R.string.fitness_temp_replace))
            TextButton(onClick = { through = null }, enabled = !saving) { Text(stringResource(R.string.fitness_permanent)) }
        }
        if (error) SaveError()
        TextButton(onClick = onEditContent, enabled = !saving) { Text(stringResource(R.string.fitness_edit_with_luli)) }
        Button(
            onClick = { onSave(days.toList(), minutes, title, instructions, through) },
            enabled = !saving && days.isNotEmpty() && title.isNotBlank() && instructions.isNotBlank() &&
                title.length <= 100 && instructions.length <= 5000,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.action_save))
        }
    }
}

@Composable
private fun WorkoutDetails(
    title: String,
    content: String,
    workout: Workout?,
    done: Boolean,
    canRecord: Boolean,
    saving: Boolean,
    error: Boolean,
    onComplete: () -> Unit,
) {
    val phases = sectionKeys.zip(sectionLabels).mapNotNull { (key, label) ->
        workout?.sections?.get(key)?.takeIf { it.isNotBlank() }?.let { label to it }
    }
    var active by remember(workout) { mutableStateOf(0) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (phases.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                phases.forEachIndexed { index, (label, _) ->
                    val shape = RoundedCornerShape(10.dp)
                    Box(
                        Modifier.weight(1f).heightIn(min = 44.dp).clip(shape)
                            .background(if (index == active) planGreen else MaterialTheme.colorScheme.surfaceContainer)
                            .selectable(index == active, role = Role.Tab, onClick = { active = index }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(stringResource(label), color = if (index == active) planCream else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
        Text(phases.getOrNull(active)?.second ?: workout?.body?.takeIf { it.isNotBlank() }
            ?: content.ifBlank { stringResource(R.string.fitness_no_actions) })
        LuliTip(workout?.sections?.get("提示").orEmpty().ifBlank { stringResource(R.string.fitness_training_tip) })
        if (error) SaveError()
        if (canRecord) Button(onClick = onComplete, modifier = Modifier.fillMaxWidth(), enabled = !saving) {
            Text(stringResource(if (done) R.string.fitness_undo else R.string.fitness_complete))
        }
    }
}

@Composable
private fun LuliTip(tip: String) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.luli_mascot), "Luli", Modifier.size(26.dp, 22.dp))
        Text(tip, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SaveError() {
    Text(stringResource(R.string.fitness_save_error), color = MaterialTheme.colorScheme.error)
}

@Composable
private fun EmptyFitnessPlanCard(onReview: () -> Unit, onCreate: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(19.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Icon(Icons.Outlined.FitnessCenter, contentDescription = null)
            Text(stringResource(R.string.fitness_plan_empty_title), style = MaterialTheme.typography.titleMedium)
            ReviewEntry(onReview)
            Button(onClick = onCreate) { Text(stringResource(R.string.fitness_plan_create)) }
        }
    }
}

private fun dayLabel(isoDay: Int): Int = when (isoDay) {
    1 -> R.string.fitness_day_monday
    2 -> R.string.fitness_day_tuesday
    3 -> R.string.fitness_day_wednesday
    4 -> R.string.fitness_day_thursday
    5 -> R.string.fitness_day_friday
    6 -> R.string.fitness_day_saturday
    else -> R.string.fitness_day_sunday
}

package app.chompass.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.chompass.AppContainer
import app.chompass.R
import app.chompass.models.FitnessPlan
import app.chompass.ui.navigation.BottomNavScrollPadding
import kotlinx.coroutines.launch

private val SessionLengths = listOf(20, 30, 45)
private val rhythms = listOf(setOf(2, 5), setOf(1, 3, 5), setOf(1, 3, 5, 7))

@Composable
fun FitnessPlanScreen(container: AppContainer, onChat: () -> Unit) {
    val savedPlan by container.prefs.fitnessPlan.collectAsState(initial = null)
    var editing by remember { mutableStateOf(false) }
    var selectedDays by remember { mutableStateOf(setOf<Int>()) }
    var sessionMinutes by remember { mutableIntStateOf(30) }
    val scope = rememberCoroutineScope()

    androidx.compose.runtime.LaunchedEffect(savedPlan, editing) {
        if (!editing) {
            selectedDays = savedPlan?.trainingDays?.toSet() ?: emptySet()
            sessionMinutes = savedPlan?.sessionMinutes ?: 30
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .padding(bottom = BottomNavScrollPadding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(R.string.fitness_plan_eyebrow),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                stringResource(R.string.nav_fitness_plan),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                stringResource(R.string.fitness_plan_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        when {
            savedPlan == null && !editing -> EmptyFitnessPlanCard(onCreate = { editing = true })
            savedPlan != null && !editing -> SavedFitnessPlanCard(
                plan = savedPlan!!.normalized(),
                onEdit = { editing = true },
                onTogglePause = {
                    savedPlan?.let { plan -> scope.launch { container.prefs.setFitnessPlan(plan.copy(paused = !plan.paused)) } }
                },
            )
        }

        if (!editing) {
            androidx.compose.material3.TextButton(onClick = onChat) { Text(stringResource(R.string.fitness_chat)) }
        }
        if (editing) {
            FitnessPlanEditor(
                selectedDays = selectedDays,
                sessionMinutes = sessionMinutes,
                onFrequency = { selectedDays = it },
                onToggleDay = { day ->
                    selectedDays = if (day in selectedDays) selectedDays - day else selectedDays + day
                },
                onSelectLength = { sessionMinutes = it },
                onCancel = {
                    editing = false
                    selectedDays = savedPlan?.trainingDays?.toSet() ?: emptySet()
                    sessionMinutes = savedPlan?.sessionMinutes ?: 30
                },
                onSave = {
                    if (selectedDays.isNotEmpty()) {
                        val plan = (savedPlan ?: FitnessPlan(emptyList(), sessionMinutes)).copy(trainingDays = selectedDays.sorted(), sessionMinutes = sessionMinutes).normalized()
                        scope.launch {
                            container.prefs.setFitnessPlan(plan)
                            editing = false
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun EmptyFitnessPlanCard(onCreate: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(24.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.size(54.dp),
            ) {
                Icon(
                    Icons.Outlined.FitnessCenter,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(14.dp),
                )
            }
            Text(
                stringResource(R.string.fitness_plan_empty_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                stringResource(R.string.fitness_plan_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onCreate) { Text(stringResource(R.string.fitness_plan_create)) }
        }
    }
}

@Composable
private fun SavedFitnessPlanCard(plan: FitnessPlan, onEdit: () -> Unit, onTogglePause: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(24.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(if (plan.paused) R.string.fitness_paused else R.string.fitness_plan_this_week), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        stringResource(R.string.fitness_plan_week_summary, plan.trainingDays.size, plan.sessionMinutes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(onClick = onEdit) { Text(stringResource(R.string.fitness_plan_edit)) }
            }
            if (plan.title.isNotBlank()) Text(plan.title, style = MaterialTheme.typography.titleMedium)
            if (plan.instructions.isNotBlank()) Text(plan.instructions, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = onTogglePause) { Text(stringResource(if (plan.paused) R.string.fitness_resume else R.string.fitness_pause)) }
            if (!plan.paused) (1..7).chunked(4).forEach { rowDays ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    rowDays.forEach { day ->
                        val training = day in plan.trainingDays
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            color = if (training) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Column(
                                Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(stringResource(dayLabel(day)), style = MaterialTheme.typography.labelMedium)
                                Text(
                                    stringResource(if (training) R.string.fitness_plan_training else R.string.fitness_plan_rest),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (training) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    repeat(4 - rowDays.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun FitnessPlanEditor(
    selectedDays: Set<Int>,
    sessionMinutes: Int,
    onFrequency: (Set<Int>) -> Unit,
    onToggleDay: (Int) -> Unit,
    onSelectLength: (Int) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(24.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.fitness_plan_editor_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                rhythms.forEach { days ->
                    FilterChip(selected = selectedDays.size == days.size, onClick = { onFrequency(days) },
                        label = { Text(stringResource(R.string.fitness_frequency, days.size)) })
                }
            }
            Text(stringResource(R.string.fitness_plan_days_label), style = MaterialTheme.typography.bodyMedium)
            (1..7).chunked(4).forEach { rowDays ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    rowDays.forEach { day ->
                        FilterChip(
                            selected = day in selectedDays,
                            onClick = { onToggleDay(day) },
                            label = { Text(stringResource(dayLabel(day))) },
                        )
                    }
                }
            }
            Text(stringResource(R.string.fitness_plan_duration_label), style = MaterialTheme.typography.bodyMedium)
            (SessionLengths + sessionMinutes).distinct().sorted().chunked(3).forEach { rowLengths ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    rowLengths.forEach { minutes ->
                        FilterChip(
                            modifier = Modifier.weight(1f),
                            selected = sessionMinutes == minutes,
                            onClick = { onSelectLength(minutes) },
                            label = { Text(stringResource(R.string.fitness_plan_minutes, minutes)) },
                        )
                    }
                    repeat(3 - rowLengths.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Text(
                stringResource(R.string.fitness_plan_optional_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onSave, enabled = selectedDays.isNotEmpty()) {
                    Text(stringResource(R.string.action_save))
                }
                OutlinedButton(onClick = onCancel) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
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

package app.chompass.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.chompass.AppContainer
import app.chompass.R
import app.chompass.data.coachGuide
import app.chompass.models.CoachGuide
import app.chompass.models.LocaleFormat
import app.chompass.models.UnitFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle

private data class Reading(val time: Instant, val value: Double)

private fun List<Reading>.byDay(today: LocalDate, zone: ZoneId): Map<LocalDate, Reading> {
    val result = mutableMapOf<LocalDate, Reading>()
    for (reading in this) {
        if (!reading.value.isFinite() || reading.value <= 0) continue
        val day = reading.time.atZone(zone).toLocalDate()
        val previous = result[day]
        if (day <= today && (previous == null || reading.time >= previous.time)) result[day] = reading
    }
    return result
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FitnessProfileCard(
    container: AppContainer,
    today: LocalDate,
    currentWeek: LocalDate,
    onUpdate: () -> Unit,
    onProgress: () -> Unit,
    onSettings: () -> Unit,
) {
    val profile by container.profileRepository.profile.collectAsState(initial = null)
    val guide by container.prefs.coachGuide.collectAsState(initial = CoachGuide())
    val weights by container.weightRepository.entries.collectAsState(initial = emptyList())
    val bodyFat by container.bodyFatRepository.entries.collectAsState(initial = emptyList())
    val heightUnit by container.prefs.heightUnit.collectAsState(initial = "cm")
    val weightUnit by container.prefs.weightUnit.collectAsState(initial = "kg")
    val zone = ZoneId.systemDefault()
    val weightByDay = remember(weights, today, zone) { weights.map { Reading(it.date, it.weightKg) }.byDay(today, zone) }
    val fatByDay = remember(bodyFat, today, zone) { bodyFat.map { Reading(it.date, it.bodyFatPercent) }.byDay(today, zone) }
    var fatSelected by rememberSaveable { mutableStateOf(false) }
    var weekOffset by rememberSaveable { mutableStateOf(0L) }
    val monday = currentWeek.plusWeeks(weekOffset)
    val dates = (0L..6L).map(monday::plusDays)
    val active = if (fatSelected) fatByDay else weightByDay
    val points = dates.mapIndexedNotNull { index, day -> active[day]?.let { index to it.value } }
    val latestPrevious = dates.asReversed().firstNotNullOfOrNull { active[it.minusWeeks(1)] }
    val delta = points.lastOrNull()?.second?.let { last -> latestPrevious?.let { last - it.value } }
    val locale = LocalConfiguration.current.locales[0]
    val dateFormat = remember(locale) { DateTimeFormatter.ofPattern("MMM d", locale) }
    val kilograms = weightUnit == "kg"
    fun displayedWeight(value: Double): Double = if (kilograms) value else UnitFormat.kgToLbs(value)
    fun format(value: Double?): String = value?.let { LocaleFormat.decimal(it, 1) } ?: "—"
    val weight = weightByDay.values.maxByOrNull { it.time }?.value ?: profile?.weightKg ?: guide.weightKg
    val fat = fatByDay.values.maxByOrNull { it.time }?.value ?: profile?.bodyFatPercentage?.times(100) ?: guide.fatPercent
    val height = profile?.heightCm ?: guide.heightCm
    val age = profile?.age
    val weightTitle = stringResource(R.string.fitness_profile_weight)
    val fatTitle = stringResource(R.string.fitness_profile_fat)
    val units = if (kilograms) "kg" else "lb"
    val chartTitle = if (fatSelected) fatTitle else weightTitle

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(stringResource(R.string.home_profile_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                ProfileMetric(Modifier.weight(1f), weightTitle, format(weight?.let(::displayedWeight)), if (weight != null) units else "", !fatSelected) { fatSelected = false }
                ProfileMetric(Modifier.weight(1f), fatTitle, format(fat), if (fat != null) "%" else "", fatSelected) { fatSelected = true }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                val metricHeight = heightUnit == "cm"
                val heightValue = height?.let { if (metricHeight) it else UnitFormat.cmToInches(it) }
                ProfileMetric(
                    Modifier.weight(1f), stringResource(R.string.fitness_profile_height), format(heightValue),
                    if (height == null) "" else if (metricHeight) "cm" else "in",
                )
                ProfileMetric(
                    Modifier.weight(1f), stringResource(R.string.fitness_profile_age), age?.toString() ?: "—",
                    if (age != null) stringResource(R.string.fitness_profile_years) else "",
                )
            }
            Surface(shape = RoundedCornerShape(13.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.fitness_profile_weekly, chartTitle),
                                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "${monday.format(dateFormat)} – ${dates.last().format(dateFormat)}",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        val previous = stringResource(R.string.fitness_profile_previous)
                        val next = stringResource(R.string.fitness_profile_next)
                        IconButton(onClick = { weekOffset-- }, modifier = Modifier.semantics { contentDescription = previous }) { Text("‹") }
                        IconButton(onClick = { weekOffset++ }, enabled = weekOffset < 0, modifier = Modifier.semantics { contentDescription = next }) { Text("›") }
                    }
                    if (points.isEmpty()) {
                        Box(Modifier.fillMaxWidth().height(55.dp), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.fitness_profile_no_readings), style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        val description = points.joinToString { (index, value) ->
                            val displayed = if (fatSelected) value else displayedWeight(value)
                            "${dates[index].format(dateFormat)} ${format(displayed)} ${if (fatSelected) "%" else units}"
                        }
                        FitnessWeekChart(points, description, fatSelected)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        dates.forEach { date ->
                            Text(
                                date.dayOfWeek.getDisplayName(TextStyle.NARROW, locale),
                                Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
                            )
                        }
                    }
                    val deltaLabel = if (delta == null) {
                        stringResource(R.string.fitness_profile_no_comparison)
                    } else {
                        val displayed = if (fatSelected) delta else displayedWeight(delta)
                        val signed = if (displayed >= 0.05) "+${format(displayed)}" else if (displayed > -0.05) format(0.0) else format(displayed)
                        val deltaUnits = if (fatSelected) stringResource(R.string.fitness_profile_percentage_points) else units
                        stringResource(R.string.fitness_profile_delta, signed, deltaUnits)
                    }
                    Text(deltaLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                TextButton(onClick = onUpdate) { Text(stringResource(R.string.fitness_profile_update)) }
                TextButton(onClick = onProgress) { Text(stringResource(R.string.fitness_profile_progress)) }
                TextButton(onClick = onSettings) { Text(stringResource(R.string.home_profile_more_settings)) }
            }
        }
    }
}

@Composable
private fun ProfileMetric(
    modifier: Modifier,
    label: String,
    value: String,
    unit: String,
    selected: Boolean = false,
    onSelect: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(11.dp)
    val interaction = if (onSelect == null) Modifier else Modifier.selectable(selected, role = Role.Button, onClick = onSelect)
    Surface(
        modifier = modifier.clip(shape).then(interaction),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        shape = shape,
    ) {
        Column(Modifier.padding(9.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall)
            Text(
                if (unit.isEmpty()) value else "$value $unit",
                style = if (onSelect == null) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun FitnessWeekChart(points: List<Pair<Int, Double>>, description: String, bodyFat: Boolean) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    val color = if (bodyFat) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    val min = points.minOf { it.second }
    val max = points.maxOf { it.second }
    Canvas(Modifier.fillMaxWidth().height(55.dp).semantics { contentDescription = description }) {
        val cell = size.width / 7
        listOf(.15f, .5f, .85f).forEach { fraction ->
            val y = size.height * fraction
            drawLine(grid, Offset(cell / 2, y), Offset(size.width - cell / 2, y), strokeWidth = 1.dp.toPx())
        }
        val coordinates = points.map { (index, value) ->
            val fraction = if (min == max) .5f else ((value - min) / (max - min)).toFloat()
            Offset(cell * (index + .5f), size.height * (.85f - .7f * fraction))
        }
        coordinates.zipWithNext().forEach { (from, to) ->
            drawLine(color, from, to, strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        }
        coordinates.forEach { drawCircle(color, radius = 3.dp.toPx(), center = it) }
    }
}

package app.chompass.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.chompass.AppContainer
import app.chompass.R
import app.chompass.data.coachGuide
import app.chompass.models.CoachGuide
import app.chompass.models.LocaleFormat
import app.chompass.models.UnitFormat
import app.chompass.services.externalhealth.AppleWatchActivity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToLong

private enum class ProfileMetricKind(val isActivity: Boolean = false) {
    WEIGHT, FAT, STEPS(true), ENERGY(true),
}

private data class WatchProfile(
    val activity: AppleWatchActivity,
    val connected: Boolean,
    val lastImport: Instant?,
)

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
    onWatchSettings: () -> Unit,
) {
    val profile by container.profileRepository.profile.collectAsState(initial = null)
    val guide by container.prefs.coachGuide.collectAsState(initial = CoachGuide())
    val weights by container.weightRepository.entries.collectAsState(initial = emptyList())
    val bodyFat by container.bodyFatRepository.entries.collectAsState(initial = emptyList())
    val heightUnit by container.prefs.heightUnit.collectAsState(initial = "cm")
    val weightUnit by container.prefs.weightUnit.collectAsState(initial = "kg")
    val zone = ZoneId.systemDefault()
    val watch by produceState<WatchProfile?>(null, container, today, zone) {
        val state = withContext(Dispatchers.IO) { container.externalHealthSync.state }
        state.collectLatest { external ->
            value = withContext(Dispatchers.Default) {
                WatchProfile(
                    activity = AppleWatchActivity.from(external.records, today, zone),
                    connected = external.address.isNotEmpty(),
                    lastImport = runCatching { Instant.parse(external.lastSync) }.getOrNull(),
                )
            }
        }
    }
    val activity = watch?.activity ?: AppleWatchActivity()
    val weightByDay = remember(weights, today, zone) { weights.map { Reading(it.date, it.weightKg) }.byDay(today, zone) }
    val fatByDay = remember(bodyFat, today, zone) { bodyFat.map { Reading(it.date, it.bodyFatPercent) }.byDay(today, zone) }
    var metric by rememberSaveable { mutableStateOf(ProfileMetricKind.WEIGHT) }
    var weekOffset by rememberSaveable { mutableStateOf(0L) }
    val monday = currentWeek.plusWeeks(weekOffset)
    val bodyDates = (0L..6L).map(monday::plusDays)
    val dates = if (metric.isActivity) (6L downTo 0L).map(today::minusDays) else bodyDates
    val weightPoints = bodyDates.mapIndexedNotNull { index, day -> weightByDay[day]?.let { index to it.value } }
    val fatPoints = bodyDates.mapIndexedNotNull { index, day -> fatByDay[day]?.let { index to it.value } }
    val points = when (metric) {
        ProfileMetricKind.WEIGHT -> weightPoints
        ProfileMetricKind.FAT -> fatPoints
        ProfileMetricKind.STEPS -> dates.mapIndexedNotNull { index, day -> activity.steps[day]?.let { index to it } }
        ProfileMetricKind.ENERGY -> dates.mapIndexedNotNull { index, day -> activity.energy[day]?.let { index to it } }
    }
    var selectedDay by rememberSaveable(dates.first().toString(), metric) { mutableStateOf<Int?>(null) }
    val selectedPoint = points.firstOrNull { it.first == selectedDay } ?: points.lastOrNull()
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
    val stepsUnit = stringResource(R.string.fitness_watch_step_unit)
    val energyUnit = stringResource(R.string.fitness_watch_kcal)
    val chartTitle = when (metric) {
        ProfileMetricKind.WEIGHT -> weightTitle
        ProfileMetricKind.FAT -> fatTitle
        ProfileMetricKind.STEPS -> stringResource(R.string.fitness_watch_steps)
        ProfileMetricKind.ENERGY -> stringResource(R.string.fitness_watch_energy)
    }
    val lastImport = watch?.lastImport
    val connected = watch?.connected == true
    val watchStatus = when {
        watch == null -> stringResource(R.string.fitness_watch_loading)
        !connected -> stringResource(R.string.fitness_watch_not_connected)
        lastImport == null -> stringResource(R.string.fitness_watch_waiting)
        else -> stringResource(
            R.string.fitness_watch_sync_time,
            LocaleFormat.mediumDateTimeZoned(zone).format(lastImport),
        )
    }
    fun steps(value: Double?): String = measurement(value?.let { LocaleFormat.integer(it.roundToLong()) } ?: "—", stepsUnit)
    fun energy(value: Double?): String = measurement(format(value), energyUnit)
    val fatUnits = stringResource(R.string.fitness_profile_percentage_points)
    fun comparison(readings: Map<LocalDate, Reading>, current: List<Pair<Int, Double>>, convert: (Double) -> Double): String? {
        val last = current.lastOrNull()?.second ?: return null
        val previous = bodyDates.asReversed().firstNotNullOfOrNull { readings[it.minusWeeks(1)] } ?: return null
        val delta = convert(last - previous.value)
        return when {
            delta >= .05 -> "+${format(delta)}"
            delta > -.05 -> format(0.0)
            else -> format(delta)
        }
    }
    val weightDelta = comparison(weightByDay, weightPoints, ::displayedWeight)
    val fatDelta = comparison(fatByDay, fatPoints) { it }
    val isFat = metric == ProfileMetricKind.FAT
    val delta = if (isFat) fatDelta else weightDelta
    val colors = MaterialTheme.colorScheme
    val chartColor = when (metric) {
        ProfileMetricKind.WEIGHT -> colors.primary
        ProfileMetricKind.FAT, ProfileMetricKind.ENERGY -> colors.tertiary
        ProfileMetricKind.STEPS -> colors.secondary
    }
    val haptics = LocalHapticFeedback.current

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.home_profile_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.align(Alignment.CenterVertically)) {
                    val metricHeight = heightUnit == "cm"
                    val heightValue = height?.let { if (metricHeight) it else UnitFormat.cmToInches(it) }
                    ProfileFact(
                        stringResource(R.string.fitness_profile_height),
                        measurement(format(heightValue), if (metricHeight) "cm" else "in"),
                    )
                    ProfileFact(
                        stringResource(R.string.fitness_profile_age),
                        measurement(age?.toString() ?: "—", stringResource(R.string.fitness_profile_years)),
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                ProfileMetric(
                    Modifier.weight(1f), weightTitle, measurement(format(weight?.let(::displayedWeight)), units),
                    metric == ProfileMetricKind.WEIGHT, colors.primary, weightPoints, weightDelta, units,
                ) { metric = ProfileMetricKind.WEIGHT }
                ProfileMetric(
                    Modifier.weight(1f), fatTitle, measurement(format(fat), "%"),
                    isFat, colors.tertiary, fatPoints, fatDelta, fatUnits,
                ) { metric = ProfileMetricKind.FAT }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                ProfileMetric(
                    Modifier.weight(1f), stringResource(R.string.fitness_watch_today_steps), steps(activity.steps[today]),
                    metric == ProfileMetricKind.STEPS, colors.secondary, source = "Apple Watch",
                ) { metric = ProfileMetricKind.STEPS }
                ProfileMetric(
                    Modifier.weight(1f), stringResource(R.string.fitness_watch_today_energy), energy(activity.energy[today]),
                    metric == ProfileMetricKind.ENERGY, colors.tertiary, source = "Apple Watch",
                ) { metric = ProfileMetricKind.ENERGY }
            }
            Surface(shape = RoundedCornerShape(13.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(
                                    if (metric.isActivity) R.string.fitness_watch_week else R.string.fitness_profile_weekly,
                                    chartTitle,
                                ),
                                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "${dates.first().format(dateFormat)} – ${dates.last().format(dateFormat)}",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        if (!metric.isActivity) {
                            val previous = stringResource(R.string.fitness_profile_previous)
                            val next = stringResource(R.string.fitness_profile_next)
                            IconButton(onClick = { weekOffset-- }, modifier = Modifier.semantics { contentDescription = previous }) { Text("‹") }
                            IconButton(onClick = { weekOffset++ }, enabled = weekOffset < 0, modifier = Modifier.semantics { contentDescription = next }) { Text("›") }
                        }
                    }
                    fun reading(value: Double): String = when (metric) {
                        ProfileMetricKind.WEIGHT -> measurement(format(displayedWeight(value)), units)
                        ProfileMetricKind.FAT -> measurement(format(value), "%")
                        ProfileMetricKind.STEPS -> steps(value)
                        ProfileMetricKind.ENERGY -> energy(value)
                    }
                    if (selectedPoint == null) {
                        Box(Modifier.fillMaxWidth().height(66.dp), contentAlignment = Alignment.Center) {
                            val emptyMessage = when {
                                !metric.isActivity -> R.string.fitness_profile_no_readings
                                watch == null -> R.string.fitness_watch_loading
                                !connected -> R.string.fitness_watch_not_connected
                                lastImport == null -> R.string.fitness_watch_waiting
                                else -> R.string.fitness_watch_no_activity
                            }
                            Text(stringResource(emptyMessage), style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        Row(
                            Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Text(
                                dates[selectedPoint.first].format(dateFormat), Modifier.alignByBaseline(),
                                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                            )
                            Text(
                                reading(selectedPoint.second), Modifier.alignByBaseline(),
                                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                            )
                        }
                        FitnessWeekChart(points, selectedPoint.first, chartColor, bars = metric.isActivity) { day, dragging ->
                            if (dragging && day != (selectedDay ?: points.last().first)) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            selectedDay = day
                        }
                    }
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(Modifier.fillMaxWidth()) {
                            dates.forEachIndexed { index, date ->
                                val value = points.firstOrNull { it.first == index }?.second
                                val selected = selectedPoint?.first == index
                                val shape = RoundedCornerShape(10.dp)
                                val modifier = Modifier.weight(1f).padding(horizontal = 1.dp).height(42.dp)
                                val interaction = if (value == null) Modifier else Modifier
                                    .clip(shape)
                                    .selectable(selected, role = Role.Button) { selectedDay = index }
                                    .semantics { contentDescription = "${date.format(dateFormat)} ${reading(value)}" }
                                Surface(
                                    modifier.then(interaction), shape = shape,
                                    color = if (selected) chartColor.copy(alpha = .16f).compositeOver(colors.surfaceContainerLow) else Color.Transparent,
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            if (metric.isActivity) LocaleFormat.integer(date.dayOfMonth) else date.dayOfWeek.getDisplayName(TextStyle.NARROW, locale),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (value == null) colors.onSurfaceVariant else colors.onSurface,
                                            fontWeight = if (value == null) FontWeight.Normal else FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (!metric.isActivity) {
                        val deltaLabel = if (delta == null) {
                            stringResource(R.string.fitness_profile_no_comparison)
                        } else {
                            stringResource(R.string.fitness_profile_delta, delta, if (isFat) fatUnits else units)
                        }
                        Text(deltaLabel, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.fitness_watch_source), style = MaterialTheme.typography.labelMedium)
                    Text(watchStatus, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
                TextButton(onClick = onWatchSettings) {
                    Text(stringResource(if (connected) R.string.fitness_watch_settings else R.string.fitness_watch_setup))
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
    reading: String,
    selected: Boolean,
    color: Color,
    points: List<Pair<Int, Double>> = emptyList(),
    delta: String? = null,
    deltaUnits: String = "",
    source: String? = null,
    onSelect: () -> Unit,
) {
    val shape = RoundedCornerShape(13.dp)
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    Surface(
        modifier = modifier.clip(shape).selectable(selected, role = Role.Button, onClick = onSelect),
        color = if (selected) color.copy(alpha = .12f).compositeOver(surface) else surface,
        border = BorderStroke(1.dp, if (selected) color else MaterialTheme.colorScheme.outlineVariant),
        shape = shape,
    ) {
        Column(Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(reading, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (source != null) {
                Box(Modifier.heightIn(min = 21.dp), contentAlignment = Alignment.CenterStart) {
                    Text(source, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 21.dp),
                    horizontalArrangement = if (delta == null) Arrangement.End else Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (delta != null) {
                        val description = stringResource(R.string.fitness_profile_delta, delta, deltaUnits)
                        Surface(
                            color = color.copy(alpha = .13f).compositeOver(surface),
                            shape = RoundedCornerShape(9.dp),
                        ) {
                            Text(
                                "$delta $deltaUnits",
                                Modifier.padding(horizontal = 5.dp, vertical = 1.dp).clearAndSetSemantics {
                                    contentDescription = description
                                },
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    if (points.isNotEmpty()) {
                        Canvas(Modifier.weight(1f, fill = false).padding(start = 4.dp).width(36.dp).height(20.dp)) {
                            drawSeries(coordinates(points, size, mini = true), color, 1.5.dp.toPx(), 1.6.dp.toPx())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileFact(label: String, reading: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            label, Modifier.alignByBaseline(),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            reading, Modifier.alignByBaseline(),
            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
        )
    }
}

private fun measurement(value: String, unit: String) = if (value == "—") value else "$value $unit"

private fun coordinates(points: List<Pair<Int, Double>>, size: Size, mini: Boolean = false): List<Offset> {
    val min = points.minOf { it.second }
    val max = points.maxOf { it.second }
    val first = points.first().first
    val span = points.last().first - first
    return points.map { (index, value) ->
        val fraction = if (min == max) .5f else ((value - min) / (max - min)).toFloat()
        val x = when {
            !mini -> (index + .5f) / 7
            span == 0 -> .5f
            else -> .075f + .85f * (index - first) / span
        }
        Offset(size.width * x, size.height * (.85f - .7f * fraction))
    }
}

private fun DrawScope.drawSeries(coordinates: List<Offset>, color: Color, stroke: Float, radius: Float) {
    coordinates.zipWithNext().forEach { (from, to) ->
        drawLine(color, from, to, strokeWidth = stroke, cap = StrokeCap.Round)
    }
    coordinates.forEach { drawCircle(color, radius = radius, center = it) }
}

@Composable
private fun FitnessWeekChart(
    points: List<Pair<Int, Double>>,
    selectedDay: Int,
    color: Color,
    bars: Boolean,
    onSelect: (Int, Boolean) -> Unit,
) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    val background = MaterialTheme.colorScheme.surfaceContainerLow
    val select by rememberUpdatedState(onSelect)
    fun nearestDay(x: Float, width: Int): Int {
        val day = x * 7 / width - .5f
        return points.minBy { abs(it.first - day) }.first
    }
    Canvas(
        Modifier.fillMaxWidth().height(66.dp)
            .pointerInput(points) {
                detectTapGestures(onTap = { select(nearestDay(it.x, size.width), false) })
            }
            .pointerInput(points) {
                detectHorizontalDragGestures { change, _ ->
                    select(nearestDay(change.position.x, size.width), true)
                }
            },
    ) {
        val cell = size.width / 7
        listOf(.15f, .5f, .85f).forEach { fraction ->
            val y = size.height * fraction
            drawLine(grid, Offset(cell / 2, y), Offset(size.width - cell / 2, y), strokeWidth = 1.dp.toPx())
        }
        if (bars) {
            val baseline = size.height * .85f
            val maxValue = points.maxOf { it.second }.coerceAtLeast(1.0)
            val barWidth = minOf(cell * .55f, 16.dp.toPx())
            points.forEach { (index, value) ->
                val height = maxOf(1.dp.toPx(), size.height * .7f * (value / maxValue).toFloat())
                drawRoundRect(
                    color = color.copy(alpha = if (index == selectedDay) 1f else .42f),
                    topLeft = Offset(cell * (index + .5f) - barWidth / 2, baseline - height),
                    size = Size(barWidth, height),
                    cornerRadius = CornerRadius(3.dp.toPx()),
                )
            }
            return@Canvas
        }
        val positions = coordinates(points, size)
        val selected = positions[points.indexOfFirst { it.first == selectedDay }]
        drawLine(
            color.copy(alpha = .55f), Offset(selected.x, 0f), Offset(selected.x, size.height),
            strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())),
        )
        drawSeries(positions, color, 2.dp.toPx(), 3.dp.toPx())
        drawCircle(background, radius = 6.dp.toPx(), center = selected)
        drawCircle(color, radius = 4.dp.toPx(), center = selected)
    }
}

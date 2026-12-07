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
import app.chompass.data.coachGuide
import app.chompass.AppContainer
import app.chompass.R
import app.chompass.models.FitnessPlan
import app.chompass.ui.navigation.BottomNavScrollPadding
import kotlinx.coroutines.launch

private val SessionLengths = listOf(20, 30, 45)
private val rhythms = listOf(setOf(2, 5), setOf(1, 3, 5), setOf(1, 3, 5, 7))

@Composable
fun FitnessPlanScreen(container: AppContainer, onChat: () -> Unit,
    onSettings: () -> Unit = {}, onProgress: () -> Unit = {}) {
    val savedPlan by container.prefs.fitnessPlan.collectAsState(initial = null)
    val profile by container.profileRepository.profile.collectAsState(initial = null)
    val guide by container.prefs.coachGuide.collectAsState(initial = app.chompass.models.CoachGuide())
    val heightUnit by container.prefs.heightUnit.collectAsState(initial = "cm")
    val weightUnit by container.prefs.weightUnit.collectAsState(initial = "kg")
    fun discuss(prompt: String) = app.chompass.ui.coach.CoachRequests.open(prompt, onChat)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 12.dp).padding(bottom = BottomNavScrollPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("我的健身计划", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("和Luli一起调整，按自己的节奏来。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        PersonalInfoSummary(basicFacts = guide.facts(), profile = profile, heightMetric = heightUnit == "cm",
            weightMetric = weightUnit == "kg", onOpenProfile = { discuss("我想补充或更新个人信息，请用资料卡引导我。") },
            onOpenProgress = onProgress, onOpenSettings = onSettings)
        val plan = savedPlan
        if (plan == null) EmptyFitnessPlanCard(onCreate = {
            discuss("请根据我们聊过的信息，和我一起制定完整的饮食与训练计划。")
        }) else SavedFitnessPlanCard(plan = plan.normalized(), onEdit = {
            discuss("我想调整当前饮食与训练计划，先问问我想改哪里，最后给我一份完整草案确认。")
        }, onTogglePause = {
            discuss(if (plan.paused) "我想恢复当前训练计划，请保留饮食目标和安排，生成待确认草案。"
                else "我想暂停训练，请保留已有饮食目标和训练内容，生成待确认草案。")
        })
        androidx.compose.material3.TextButton(onClick = onChat) { Text("和Luli聊聊") }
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
            plan.nutrition?.let { nutrition ->
                Text("饮食目标", style = MaterialTheme.typography.titleSmall)
                Text(nutrition.summary())
                Text(nutrition.guidance)
            }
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


private fun dayLabel(isoDay: Int): Int = when (isoDay) {
    1 -> R.string.fitness_day_monday
    2 -> R.string.fitness_day_tuesday
    3 -> R.string.fitness_day_wednesday
    4 -> R.string.fitness_day_thursday
    5 -> R.string.fitness_day_friday
    6 -> R.string.fitness_day_saturday
    else -> R.string.fitness_day_sunday
}

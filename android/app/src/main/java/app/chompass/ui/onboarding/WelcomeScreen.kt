package app.chompass.ui.onboarding

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chompass.R
import kotlinx.coroutines.delay

@Composable
fun WelcomeScreen(onGreet: () -> Unit) {
    var showTitle by remember { mutableStateOf(false) }
    var lineCount by remember { mutableStateOf(0) }
    var showMascot by remember { mutableStateOf(false) }
    var showAction by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        delay(220)
        showTitle = true
        delay(260)
        lineCount = 1
        delay(260)
        lineCount = 2
        delay(160)
        showMascot = true
        delay(450)
        showAction = true
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        AnimatedVisibility(
            visible = showTitle,
            enter = fadeIn(tween(600)) + slideInVertically(tween(600)) { it / 5 },
        ) {
            Text(
                stringResource(R.string.welcome_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-1.2).sp,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        listOf(R.string.welcome_wish_food, R.string.welcome_wish_sleep).forEachIndexed { index, label ->
            AnimatedVisibility(visible = lineCount > index, enter = fadeIn(tween(450)) + slideInVertically { it / 4 }) {
                Text(stringResource(label), style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            }
        }
        AnimatedVisibility(
            visible = showMascot,
            enter = fadeIn(tween(700)) + slideInVertically(tween(700)) { it / 6 },
        ) {
            ZhouzhouMascot(
                modifier = Modifier
                    .padding(top = 14.dp)
                    .size(228.dp)
                    .semantics { contentDescription = "舟舟，大耳朵星星形象" },
            )
        }
        Spacer(Modifier.height(14.dp))
        AnimatedVisibility(
            visible = showAction,
            enter = fadeIn(tween(450)) + slideInVertically(tween(450)) { it / 4 },
        ) {
            Button(onClick = onGreet, modifier = Modifier.padding(horizontal = 20.dp)) {
                Text(
                    stringResource(R.string.welcome_greet),
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
internal fun ZhouzhouMascot(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "zhouzhou-sway")
    val degrees by transition.animateFloat(-2f, 2f,
        infiniteRepeatable(tween(2000), androidx.compose.animation.core.RepeatMode.Reverse), label = "sway")
    androidx.compose.foundation.Image(
        painter = androidx.compose.ui.res.painterResource(R.drawable.zhouzhou_mascot),
        contentDescription = "舟舟，大耳朵星星伙伴",
        modifier = modifier.graphicsLayer { rotationZ = degrees },
    )
}

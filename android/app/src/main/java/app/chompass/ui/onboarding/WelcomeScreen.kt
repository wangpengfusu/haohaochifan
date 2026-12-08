package app.chompass.ui.onboarding

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chompass.R
import app.chompass.ui.theme.AppMotion
import kotlinx.coroutines.delay

@Composable
fun WelcomeScreen(onGreet: () -> Unit) {
    var showTitle by remember { mutableStateOf(false) }
    var showFoodWish by remember { mutableStateOf(false) }
    var showSleepWish by remember { mutableStateOf(false) }
    var showMascot by remember { mutableStateOf(false) }
    var showAction by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        showTitle = true
        delay(300)
        showFoodWish = true
        delay(280)
        showSleepWish = true
        delay(280)
        showMascot = true
        delay(360)
        showAction = true
    }

    Box(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            WelcomeReveal(showTitle) {
                Text(
                    stringResource(R.string.welcome_title),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-1.2).sp,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            WelcomeReveal(showFoodWish) {
                Text(
                    stringResource(R.string.welcome_wish_food),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            WelcomeReveal(showSleepWish) {
                Text(
                    stringResource(R.string.welcome_wish_sleep),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            WelcomeReveal(
                visible = showMascot,
                modifier = Modifier.padding(top = 14.dp).size(228.dp),
            ) {
                LuliMascot(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { contentDescription = "Luli" },
                    animate = showMascot,
                )
            }
            Spacer(Modifier.height(14.dp))
            WelcomeReveal(
                visible = showAction,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            ) {
                Button(
                    onClick = onGreet,
                    enabled = showAction,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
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
}

/**
 * Keeps every welcome row measured from the first frame. Only alpha and an
 * offset animate, so revealing a row never reflows the rows below it.
 */
@Composable
private fun WelcomeReveal(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(260, easing = AppMotion.EasingDecelerate),
        label = "welcome-alpha",
    )
    val offsetY by animateDpAsState(
        targetValue = if (visible) 0.dp else 10.dp,
        animationSpec = tween(260, easing = AppMotion.EasingDecelerate),
        label = "welcome-offset",
    )
    Box(modifier.offset(y = offsetY).alpha(alpha)) {
        content()
    }
}

@Composable
internal fun LuliMascot(modifier: Modifier = Modifier, animate: Boolean = true) {
    val degrees = if (animate) {
        val transition = rememberInfiniteTransition(label = "zhouzhou-sway")
        val sway by transition.animateFloat(-2f, 2f,
            infiniteRepeatable(
                tween(3600, easing = AppMotion.EasingStandard),
                androidx.compose.animation.core.RepeatMode.Reverse,
            ),
            label = "sway",
        )
        sway
    } else {
        0f
    }
    androidx.compose.foundation.Image(
        painter = androidx.compose.ui.res.painterResource(R.drawable.luli_mascot),
        contentDescription = "Luli",
        modifier = modifier.graphicsLayer { rotationZ = degrees },
    )
}

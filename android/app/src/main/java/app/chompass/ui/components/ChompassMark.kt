package app.chompass.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chompass.R
import app.chompass.ui.theme.AppMotion
import app.chompass.ui.theme.AppThemeColor
import app.chompass.ui.theme.ChompassTheme
import app.chompass.ui.theme.ChompassTraitsDefaults

@Composable
fun ChompassMark(
    modifier: Modifier = Modifier,
    playIntro: Boolean = false,
    idleSway: Boolean = true,
    contentDescription: String? = null,
) {
    val paused by rememberSystemMotionPaused()
    val animateIntro = playIntro && !paused
    val introAlpha = remember { Animatable(if (animateIntro) 0f else 1f) }
    LaunchedEffect(animateIntro) {
        if (animateIntro) {
            introAlpha.snapTo(0f)
            introAlpha.animateTo(1f, tween(AppMotion.MarkInMs, easing = AppMotion.MarkInEasing))
        } else {
            introAlpha.snapTo(1f)
        }
    }

    val idleMotion = idleSway && !paused && ChompassTraitsDefaults.ambientMotion()
    val idle = if (idleMotion) rememberInfiniteTransition(label = "markIdle") else null
    val floatState = idle?.animateFloat(
        initialValue = 0f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = keyframes {
                durationMillis = AppMotion.MarkFloatMs
                1f at AppMotion.MarkFloatMs / 2 with AppMotion.MarkFloatEasing
            },
        ),
        label = "markFloat",
    )
    Image(
        painter = painterResource(R.drawable.luli_mascot),
        contentDescription = contentDescription,
        modifier = modifier
            .aspectRatio(1f)
            .graphicsLayer {
                alpha = introAlpha.value
                translationY = -(floatState?.value ?: 0f) * size.minDimension * AppMotion.MarkFloatRise
            },
    )
}

@Composable
fun ChompassWordmark(
    modifier: Modifier = Modifier,
    fontSize: TextUnit,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    Text(
        text = stringResource(R.string.app_name),
        modifier = modifier,
        color = color,
        style = MaterialTheme.typography.headlineMedium.copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = fontSize,
        ),
    )
}

/** Mark + wordmark + tagline lockup for the About screen: idle float, no intro. */
@Composable
fun ChompassBrandHeader(modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        ChompassMark(modifier = Modifier.size(64.dp), idleSway = true)
        Spacer(Modifier.height(8.dp))
        ChompassWordmark(fontSize = 26.sp)
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.about_brand_tagline),
            style = MaterialTheme.typography.bodySmall,
            fontStyle = FontStyle.Italic,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Preview(name = "Mark light", showBackground = true, backgroundColor = 0xFFFFF6EC)
@Preview(
    name = "Mark dark",
    showBackground = true,
    backgroundColor = 0xFF170E16,
    uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun ChompassMarkPreview() {
    ChompassTheme(themeColor = AppThemeColor.PLUM) {
        ChompassMark(modifier = Modifier.size(160.dp), playIntro = false)
    }
}

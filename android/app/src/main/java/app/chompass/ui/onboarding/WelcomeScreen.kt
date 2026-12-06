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
            PearWaveMascot(
                modifier = Modifier
                    .padding(top = 14.dp)
                    .size(228.dp)
                    .semantics { contentDescription = "舟舟，梨子形象，正在挥手" },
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
internal fun PearWaveMascot(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "zhouzhou-wave")
    val waveDegrees by transition.animateFloat(
        initialValue = -7f,
        targetValue = 12f,
        animationSpec = infiniteRepeatable(animation = tween(850), repeatMode = androidx.compose.animation.core.RepeatMode.Reverse),
        label = "wave",
    )

    Canvas(modifier) {
        val scale = size.width / 240f
        val xOffset = (size.width - 240f * scale) / 2f
        val yOffset = (size.height - 240f * scale) / 2f
        fun point(x: Float, y: Float) = Offset(xOffset + x * scale, yOffset + y * scale)
        val outline = Color(0xFFA9BF73)
        val pear = Color(0xFFD5E69A)
        val stroke = Stroke(width = 3f * scale, cap = StrokeCap.Round)

        val body = Path().apply {
            moveTo(point(120f, 53f).x, point(120f, 53f).y)
            cubicTo(point(99f, 50f).x, point(99f, 50f).y, point(91f, 67f).x, point(91f, 67f).y, point(88f, 91f).x, point(88f, 91f).y)
            cubicTo(point(84f, 119f).x, point(84f, 119f).y, point(73f, 135f).x, point(73f, 135f).y, point(61f, 159f).x, point(61f, 159f).y)
            cubicTo(point(48f, 187f).x, point(48f, 187f).y, point(69f, 225f).x, point(69f, 225f).y, point(120f, 228f).x, point(120f, 228f).y)
            cubicTo(point(171f, 225f).x, point(171f, 225f).y, point(192f, 187f).x, point(192f, 187f).y, point(179f, 159f).x, point(179f, 159f).y)
            cubicTo(point(167f, 135f).x, point(167f, 135f).y, point(156f, 119f).x, point(156f, 119f).y, point(152f, 91f).x, point(152f, 91f).y)
            cubicTo(point(149f, 67f).x, point(149f, 67f).y, point(141f, 50f).x, point(141f, 50f).y, point(120f, 53f).x, point(120f, 53f).y)
            close()
        }
        drawPath(body, pear)
        drawPath(body, outline, style = stroke)

        val leaf = Path().apply {
            moveTo(point(127f, 44f).x, point(127f, 44f).y)
            cubicTo(point(141f, 25f).x, point(141f, 25f).y, point(162f, 26f).x, point(162f, 26f).y, point(174f, 39f).x, point(174f, 39f).y)
            cubicTo(point(163f, 53f).x, point(163f, 53f).y, point(144f, 57f).x, point(144f, 57f).y, point(127f, 44f).x, point(127f, 44f).y)
            close()
        }
        drawPath(leaf, Color(0xFF73935B))
        drawPath(leaf, Color(0xFF557847), style = Stroke(width = 2f * scale))
        drawLine(Color(0xFF7C583E), point(119f, 52f), point(126f, 24f), 5f * scale, cap = StrokeCap.Round)

        drawCircle(Color(0xFF385541), 5f * scale, point(103f, 119f))
        drawCircle(Color(0xFF385541), 5f * scale, point(145f, 119f))
        drawCircle(Color(0xFFE9A995).copy(alpha = .8f), 8f * scale, point(90f, 134f))
        drawCircle(Color(0xFFE9A995).copy(alpha = .8f), 8f * scale, point(158f, 134f))
        val smile = Path().apply {
            moveTo(point(110f, 137f).x, point(110f, 137f).y)
            cubicTo(point(117f, 149f).x, point(117f, 149f).y, point(130f, 149f).x, point(130f, 149f).y, point(138f, 137f).x, point(138f, 137f).y)
        }
        drawPath(smile, Color(0xFF80614D), style = Stroke(width = 3f * scale, cap = StrokeCap.Round))

        rotate(degrees = waveDegrees, pivot = point(176f, 137f)) {
            val arm = Path().apply {
                moveTo(point(163f, 146f).x, point(163f, 146f).y)
                cubicTo(point(177f, 139f).x, point(177f, 139f).y, point(183f, 126f).x, point(183f, 126f).y, point(188f, 105f).x, point(188f, 105f).y)
                lineTo(point(192f, 87f).x, point(192f, 87f).y)
                cubicTo(point(194f, 78f).x, point(194f, 78f).y, point(203f, 80f).x, point(203f, 80f).y, point(202f, 90f).x, point(202f, 90f).y)
                lineTo(point(199f, 111f).x, point(199f, 111f).y)
                cubicTo(point(196f, 132f).x, point(196f, 132f).y, point(183f, 150f).x, point(183f, 150f).y, point(168f, 157f).x, point(168f, 157f).y)
                close()
            }
            drawPath(arm, pear)
            drawPath(arm, outline, style = Stroke(width = 2.5f * scale, cap = StrokeCap.Round))
            drawLine(outline, point(192f, 82f), point(190f, 70f), 2f * scale, cap = StrokeCap.Round)
            drawLine(outline, point(199f, 83f), point(202f, 73f), 2f * scale, cap = StrokeCap.Round)
        }

        drawLine(outline, point(103f, 220f), point(103f, 230f), 4f * scale, cap = StrokeCap.Round)
        drawLine(outline, point(141f, 220f), point(141f, 230f), 4f * scale, cap = StrokeCap.Round)
    }
}

package app.chompass.ui.coach

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chompass.R
import app.chompass.services.ai.FoodCompanionStore

@Composable
internal fun FoodCompanionHeader() {
    val state by FoodCompanionStore.current.collectAsState()
    val data = state.food
    val speech = when {
        data != null -> data.origin.joinToString("\n")
        state.loading -> stringResource(R.string.companion_food_loading)
        else -> stringResource(R.string.companion_food_greeting)
    }
    val transition = rememberInfiniteTransition(label = "luli-sway")
    val degrees by transition.animateFloat(-2f, 2f,
        infiniteRepeatable(tween(2000), RepeatMode.Reverse), label = "sway")
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(22.dp))
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(66.dp, 57.dp).graphicsLayer { rotationZ = degrees }) {
            Image(painterResource(R.drawable.luli_mascot), "Luli", Modifier.fillMaxSize())
            data?.let { food ->
                Canvas(Modifier.fillMaxSize()) {
                    val color = Color(android.graphics.Color.parseColor(food.color))
                    val x = size.width * .22f
                    val y = size.height * .02f
                    val w = size.width * .56f
                    val h = size.height * .24f
                    when (food.shape) {
                        "slice" -> drawPath(Path().apply {
                            moveTo(x + w / 2, y); lineTo(x + w, y + h); lineTo(x, y + h); close()
                        }, color)
                        "round" -> drawOval(color, Offset(x, y), Size(w, h))
                        "leaf" -> drawPath(Path().apply {
                            moveTo(x, y + h); quadraticBezierTo(x, y, x + w, y)
                            quadraticBezierTo(x + w, y + h, x, y + h); close()
                        }, color)
                        "bowl" -> drawArc(color, 0f, 180f, true, Offset(x, y), Size(w, h))
                        else -> {
                            drawOval(color, Offset(x, y), Size(w, h))
                            drawLine(Color(0xFF8BA567), Offset(x, y + h * .8f), Offset(x + w, y + h * .8f), size.height * .05f)
                            for (i in 1..3) drawCircle(Color(0xFFFFE9BD), size.width * .018f, Offset(x + w * i / 4, y + h * .4f))
                        }
                    }
                }
            }
        }
        val bubbleColor = MaterialTheme.colorScheme.surfaceContainerHighest
        Canvas(Modifier.size(7.dp, 10.dp)) {
            drawPath(Path().apply {
                moveTo(0f, size.height / 2)
                lineTo(size.width, 0f)
                lineTo(size.width, size.height)
                close()
            }, bubbleColor)
        }
        Box(
            Modifier.weight(1f)
                .background(bubbleColor, RoundedCornerShape(16.dp))
                .padding(horizontal = 9.dp, vertical = 7.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Crossfade(targetState = speech, label = "luli-speech") { text ->
                Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

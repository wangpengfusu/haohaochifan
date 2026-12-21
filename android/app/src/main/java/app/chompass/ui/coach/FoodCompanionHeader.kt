package app.chompass.ui.coach

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chompass.R
import app.chompass.services.ai.FoodCompanion
import app.chompass.services.ai.FoodCompanionStore
import app.chompass.services.ai.FoodCompanionUiState
import kotlinx.coroutines.delay

@Composable
internal fun CompanionConversation(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    state: FoodCompanionUiState = FoodCompanionStore.current.collectAsState().value,
    content: @Composable () -> Unit,
) {
    val data = state.food
    val speech = when {
        data != null -> data.origin.joinToString("\n")
        state.loading -> stringResource(R.string.companion_food_loading)
        else -> stringResource(R.string.companion_food_greeting)
    }
    var replay by remember(state) { mutableIntStateOf(0) }
    var speaking by remember(state, replay) {
        mutableStateOf(state.revision == 0L || state.loading || data != null || replay > 0)
    }
    LaunchedEffect(state, replay) {
        delay(3_000)
        speaking = false
    }

    // Only the speech takes up space. The same tap target stays over the first
    // message when the frame collapses and scrolls away with that message.
    var headerHeight by remember { mutableIntStateOf(0) }
    Box(modifier.clipToBounds()) {
        Column(Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = speaking,
                modifier = Modifier.onSizeChanged { headerHeight = it.height },
                enter = expandVertically(tween(180), expandFrom = Alignment.Top) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180), shrinkTowards = Alignment.Top) + fadeOut(tween(180)),
            ) {
                SpeechFrame(speech)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) { content() }
        }
        if (speaking || listState.firstVisibleItemIndex == 0) {
            CompanionButton(
                data = data,
                speaking = speaking,
                onReplay = { replay++ },
                modifier = Modifier.offset {
                    val centered = (headerHeight + 6.dp.roundToPx() - 48.dp.roundToPx()) / 2
                    val scroll = if (speaking) 0 else listState.firstVisibleItemScrollOffset
                    IntOffset(14.dp.roundToPx(), centered.coerceAtLeast(5.dp.roundToPx()) - scroll)
                },
            )
        }
    }
}

@Composable
private fun SpeechFrame(speech: String) {
    Row(
        Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(21.dp))
            .padding(start = 49.dp, end = 9.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val bubbleColor = MaterialTheme.colorScheme.surfaceContainerHighest
        Canvas(Modifier.size(7.dp, 10.dp)) {
            drawPath(Path().apply {
                moveTo(0f, size.height / 2)
                lineTo(size.width, 0f)
                lineTo(size.width, size.height)
                close()
            }, bubbleColor)
        }
        Text(
            text = speech,
            modifier = Modifier.background(bubbleColor, RoundedCornerShape(16.dp))
                .padding(horizontal = 13.dp, vertical = 6.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun CompanionButton(
    data: FoodCompanion?,
    speaking: Boolean,
    onReplay: () -> Unit,
    modifier: Modifier,
) {
    val tilt = remember { Animatable(0f) }
    LaunchedEffect(speaking) {
        tilt.snapTo(0f)
        if (speaking) {
            tilt.animateTo(0f, keyframes {
                durationMillis = 460
                -8f at 195
                4f at 345
            })
        }
    }
    Box(
        modifier.size(48.dp).clip(RoundedCornerShape(50))
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.companion_replay),
                onClick = onReplay,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(33.dp, 28.5.dp).graphicsLayer { rotationZ = tilt.value }) {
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
    }
}

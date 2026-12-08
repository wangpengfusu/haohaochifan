package app.chompass.ui.onboarding

import android.icu.text.BreakIterator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chompass.R

private const val CHARACTER_INTERVAL_MS = 150
private const val CHARACTER_FADE_MS = 240
private const val LINE_PAUSE_MS = 180

@Composable
fun WelcomeScreen(onGreet: () -> Unit) {
    val title = stringResource(R.string.welcome_title)
    val foodWish = stringResource(R.string.welcome_wish_food)
    val sleepWish = stringResource(R.string.welcome_wish_sleep)
    val titleCharacters = remember(title) { welcomeCharacters(title) }
    val foodCharacters = remember(foodWish) { welcomeCharacters(foodWish) }
    val sleepCharacters = remember(sleepWish) { welcomeCharacters(sleepWish) }
    val foodStart = titleCharacters.size * CHARACTER_INTERVAL_MS + LINE_PAUSE_MS
    val sleepStart = foodStart + foodCharacters.size * CHARACTER_INTERVAL_MS + LINE_PAUSE_MS
    val duration = sleepStart + (sleepCharacters.size - 1).coerceAtLeast(0) * CHARACTER_INTERVAL_MS + CHARACTER_FADE_MS
    val elapsed = remember(title, foodWish, sleepWish) { Animatable(0f) }
    var showAction by remember(elapsed) { mutableStateOf(false) }
    val buttonAlpha by animateFloatAsState(
        if (showAction) 1f else 0f,
        tween(CHARACTER_FADE_MS, easing = LinearEasing),
        label = "welcome-action",
    )

    LaunchedEffect(elapsed) {
        elapsed.animateTo(duration.toFloat(), tween(duration, easing = LinearEasing))
        showAction = true
    }

    Box(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        contentAlignment = BiasAlignment(horizontalBias = 0f, verticalBias = -.34f),
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 352.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            WelcomeLine(
                title, titleCharacters, elapsed.value, MaterialTheme.colorScheme.onBackground,
                MaterialTheme.typography.titleMedium.copy(
                    fontSize = 20.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Left,
                ),
            )
            Spacer(Modifier.height(18.dp))
            val wishStyle = MaterialTheme.typography.headlineMedium.copy(
                fontSize = 32.sp,
                lineHeight = 38.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            WelcomeLine(foodWish, foodCharacters, elapsed.value - foodStart, MaterialTheme.colorScheme.primary, wishStyle)
            Spacer(Modifier.height(12.dp))
            WelcomeLine(sleepWish, sleepCharacters, elapsed.value - sleepStart, MaterialTheme.colorScheme.primary, wishStyle)
            Spacer(Modifier.height(26.dp))
            Image(
                painter = painterResource(R.drawable.luli_mascot),
                contentDescription = "Luli",
                modifier = Modifier.widthIn(max = 228.dp).fillMaxWidth().aspectRatio(900f / 697f),
            )
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = onGreet,
                enabled = showAction,
                modifier = Modifier.widthIn(min = 192.dp)
                    .heightIn(min = 52.dp).graphicsLayer { alpha = buttonAlpha },
            ) {
                Text(
                    stringResource(R.string.welcome_greet),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

private fun welcomeCharacters(text: String): List<IntRange> {
    val iterator = BreakIterator.getCharacterInstance().apply { setText(text) }
    return buildList {
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            if (text.substring(start, end).any { !it.isWhitespace() }) add(start until end)
            start = end
            end = iterator.next()
        }
    }
}

/** Vary only glyph opacity so wrapping, alignment and the accessible text stay stable. */
@Composable
private fun WelcomeLine(text: String, characters: List<IntRange>, elapsed: Float, color: Color, style: TextStyle) {
    val line = buildAnnotatedString {
        append(text)
        characters.forEachIndexed { index, character ->
            val alpha = ((elapsed - index * CHARACTER_INTERVAL_MS) / CHARACTER_FADE_MS).coerceIn(0f, 1f)
            addStyle(SpanStyle(color = color.copy(alpha = alpha)), character.first, character.last + 1)
        }
    }
    Text(line, modifier = Modifier.fillMaxWidth(), color = color, style = style)
}

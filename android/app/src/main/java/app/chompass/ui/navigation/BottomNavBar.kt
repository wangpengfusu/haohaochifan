package app.chompass.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.keyframes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material.icons.outlined.SoupKitchen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chompass.R
import kotlin.math.abs
import kotlin.math.sign

data class BottomTab(val route: String, val icon: ImageVector, @get:StringRes val labelRes: Int, val weight: Float)

val BottomTabs = listOf(
    BottomTab(ChompassRoutes.COACH, Icons.Outlined.ChatBubbleOutline, R.string.nav_zhouzhou, .82f),
    BottomTab(ChompassRoutes.HOME, Icons.Outlined.SoupKitchen, R.string.nav_today_intake, 1f),
    BottomTab(ChompassRoutes.FITNESS_PLAN, Icons.Outlined.FitnessCenter, R.string.nav_fitness_plan, 1.14f),
)

/** The three primary destinations remain visible when AI is not configured. */
@Suppress("UNUSED_PARAMETER")
fun bottomTabs(showCoachTab: Boolean = true): List<BottomTab> = BottomTabs

val BottomNavScrollPadding: Dp
    @Composable get() = 72.dp + with(LocalDensity.current) {
        WindowInsets.navigationBars.getBottom(this).toDp()
    }

val BottomNavDockedControlPadding = 68.dp
val BottomOverlayPadding = BottomNavDockedControlPadding + 16.dp
val BottomFabScrollClearance = 72.dp

/** Primary navigation approved in fitness-plan V2. See the repository AGENTS.md. */
@Composable
fun ChompassBottomBar(currentRoute: String?, onTab: (String) -> Unit) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val surface = if (dark) Color(0xFF24352B) else Color(0xFFFFFEFB)
    val border = if (dark) Color(0xFF425246) else Color(0xFFE4E6DB)
    val foreground = if (dark) Color(0xFFC6D4C5) else Color(0xFF5C6D60)
    val active = if (dark) Color(0xFFF4F7ED) else Color(0xFF294D3B)
    val barShape = RoundedCornerShape(21.dp)
    val itemShape = RoundedCornerShape(16.dp)
    val tabBounds = remember { mutableStateMapOf<String, Rect>() }
    val target = currentRoute?.let(tabBounds::get)
    val indicator = remember { Animatable(Rect.Zero, Rect.VectorConverter) }
    val density = LocalDensity.current

    LaunchedEffect(target, density) {
        val start = indicator.value
        if (target == null || start == Rect.Zero) {
            indicator.snapTo(target ?: Rect.Zero)
        } else {
            val distance = target.center.x - start.center.x
            if (abs(distance) < with(density) { 1.dp.toPx() }) {
                indicator.snapTo(target)
            } else {
                val middle = lerp(start, target, .54f)
                val stretch = minOf(.38f * abs(distance), .26f * target.width)
                val stretched = if (distance > 0) middle.copy(right = middle.right + stretch)
                else middle.copy(left = middle.left - stretch)
                val overshoot = minOf(abs(distance) * .08f, with(density) { 4.dp.toPx() }) * distance.sign
                val settled = target.translate(Offset(overshoot, 0f)).deflate(with(density) { 1.5.dp.toPx() })
                    .copy(top = target.top, bottom = target.bottom)
                val recoil = target.translate(Offset(-overshoot * .35f, 0f))
                indicator.animateTo(target, keyframes {
                    durationMillis = 425
                    start at 0 with CubicBezierEasing(.28f, .1f, .5f, .85f)
                    stretched at 145 with CubicBezierEasing(.3f, .4f, .45f, 1f)
                    settled at 280 with LinearOutSlowInEasing
                    recoil at 350 with LinearOutSlowInEasing
                })
            }
        }
    }

    Box(
        Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(start = 15.dp, end = 15.dp, bottom = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.widthIn(max = 390.dp).fillMaxWidth().shadow(8.dp, barShape)
                .background(surface, barShape).border(1.dp, border, barShape)
                .padding(5.dp)
                .drawWithCache {
                    val fill = Brush.verticalGradient(
                        if (dark) listOf(Color(0xB3639677), Color(0x80517C67))
                        else listOf(Color(0xBCD9ECD4), Color(0x9EB6D7B6)),
                        endY = size.height,
                    )
                    val highlight = Brush.verticalGradient(
                        if (dark) listOf(Color(0xA6E3FFEA), Color(0x406CB695))
                        else listOf(Color(0xFFF9FFFA), Color(0xA68EBB9A)),
                        endY = size.height,
                    )
                    val stroke = 1.dp.toPx()
                    onDrawBehind {
                        if (target != null) {
                            val bounds = indicator.value.takeUnless { it == Rect.Zero } ?: target
                            drawRoundRect(fill, bounds.topLeft, bounds.size, CornerRadius(bounds.height / 2))
                            val rim = bounds.deflate(stroke / 2)
                            drawRoundRect(highlight, rim.topLeft, rim.size, CornerRadius(rim.height / 2), style = Stroke(stroke))
                        }
                    }
                }
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            bottomTabs().forEach { item ->
                val selected = item.route == currentRoute
                val tint = if (selected) active else foreground
                Row(
                    Modifier.weight(item.weight).heightIn(min = 44.dp)
                        .onPlaced { coordinates ->
                            val size = coordinates.size
                            tabBounds[item.route] = Rect(coordinates.positionInParent(), Size(size.width.toFloat(), size.height.toFloat()))
                        }
                        .clip(itemShape)
                        .selectable(selected = selected, role = Role.Tab, onClick = { onTab(item.route) })
                        .padding(horizontal = 2.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(17.dp))
                    Text(
                        stringResource(item.labelRes), color = tint, fontSize = 12.sp,
                        fontWeight = FontWeight.Bold, lineHeight = 14.sp, textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

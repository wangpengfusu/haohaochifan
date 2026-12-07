package app.chompass.ui.coach
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chompass.services.ai.FoodCompanionStore
import app.chompass.ui.onboarding.ZhouzhouMascot

@Composable
internal fun FoodCompanionHeader() {
    val data by FoodCompanionStore.current.collectAsState()
    val transition = rememberInfiniteTransition(label = "hood-sway")
    val degrees by transition.animateFloat(-2f, 2f,
        infiniteRepeatable(tween(2000), RepeatMode.Reverse), label = "sway")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(68.dp, 59.dp).graphicsLayer { rotationZ = degrees }) {
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(app.chompass.R.drawable.zhouzhou_mascot), "舟舟", Modifier.fillMaxSize())
            data?.let { food ->
                Canvas(Modifier.fillMaxSize()) {
                    val color = Color(android.graphics.Color.parseColor(food.color))
                    val x = size.width * .22f; val y = size.height * .02f
                    val w = size.width * .56f; val h = size.height * .28f
                    when (food.shape) {
                        "slice" -> drawPath(Path().apply { moveTo(x+w/2,y);lineTo(x+w,y+h);lineTo(x,y+h);close() },color)
                        "round" -> drawOval(color, Offset(x,y), Size(w,h))
                        "leaf" -> drawPath(Path().apply {
                            moveTo(x,y+h);quadraticBezierTo(x,y,x+w,y);quadraticBezierTo(x+w,y+h,x,y+h);close()
                        },color)
                        "bowl" -> drawArc(color,0f,180f,true,Offset(x,y),Size(w,h))
                        else -> {
                            drawOval(color, Offset(x,y), Size(w,h))
                            if(food.shape == "bun") {
                                drawOval(color,Offset(x,size.height*.75f),Size(w,size.height*.12f))
                                drawLine(Color(0xFF8E5A39),Offset(x,size.height*.76f),Offset(x+w,size.height*.76f),size.height*.025f)
                                drawLine(Color(0xFF8BA567),Offset(x,y+h*.8f),Offset(x+w,y+h*.8f),size.height*.06f)
                                for(i in 1..3) drawCircle(Color(0xFFFFE9BD),size.width*.018f,Offset(x+w*i/4,y+h*.4f))
                            }
                        }
                    }
                }
            }
        }
        data?.let { food ->
            Column(Modifier.weight(1f)) {
                food.origin.forEach { Text(it, fontSize=12.sp, lineHeight=16.sp,
                    color=MaterialTheme.colorScheme.onSurfaceVariant, maxLines=2) }
                Text("AI 食物小知识",fontSize=9.sp,lineHeight=11.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

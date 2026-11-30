package io.github.yhzion.velo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.ui.theme.KeyCapColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Shared physical face. The orange index belongs to the cap; only its base carries pane status. */
internal fun DrawScope.drawDialFace(
    role: DialRole, travel: Float = 0f, angle: Float = 0f,
    pigment: Color = Color.Transparent, intensity: Float = 0f,
) {
    val r = size.minDimension * .45f
    val c = center + Offset(0f, (-1f + travel * 2f).dp.toPx())
    val shadow = c + Offset(.6.dp.toPx(), 2.3.dp.toPx())
    drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha=.62f), Color.Black.copy(alpha=.35f), Color.Transparent), shadow, r*1.13f),r*1.13f,shadow)
    if (intensity > 0f) {
        // A band at the foot of the skirt. The soft edge falls into the gap around the cap.
        val rim = r * 1.02f
        val reach = r * 1.15f
        drawCircle(Brush.radialGradient(
            0f to Color.Transparent, .82f to Color.Transparent,
            .88f to pigment.copy(alpha = intensity), .93f to pigment.copy(alpha = intensity * .50f),
            1f to Color.Transparent,
            center = c, radius = reach), reach, c)
        drawCircle(pigment.copy(alpha = intensity), rim, c, style = Stroke(1.5.dp.toPx()))
    }
    drawCircle(Brush.verticalGradient(listOf(Color(0xff48494d), KeyCapColors.base.skirtBottom)),r,c)
    val face = c - Offset(0f,(2.1f - 1.3f * travel).dp.toPx())
    drawCircle(Brush.linearGradient(listOf(Color(0xff5c5d60), Color(0xff303135),Color(0xff202124)),
        face-Offset(r,r),face+Offset(r,r)),r*.94f,face)
    drawCircle(Brush.linearGradient(listOf(Color(0xff444549),Color(0xff36373b),Color(0xff303135)),
        face-Offset(r,r),face+Offset(r,r)),r*.83f,face)
    drawCircle(Color.White.copy(alpha=.11f),r*.83f,face,style=Stroke(.55.dp.toPx()))
    drawCircle(Color.Black.copy(alpha=.18f),r*.64f,face,style=Stroke(.65.dp.toPx()))
    val ink = Color(0xffc4c4c7)
    val q = r * .22f
    val pen = 1.dp.toPx()
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
        drawLine(ink, face + Offset(x1*q, y1*q), face + Offset(x2*q, y2*q), pen)
    when (role) {
        DialRole.Next -> drawCircle(Color.White.copy(alpha=.08f),r*.28f,face,style=Stroke(.55.dp.toPx()))
        DialRole.Scroll -> {
            line(0f, -1f, 0f, 1f)
            for (end in listOf(-1f, 1f)) {
                line(0f, end, -.55f, end*.4f); line(0f, end, .55f, end*.4f)
            }
        }
        DialRole.Tabs -> {
            line(-.9f, .65f, -.45f, -.65f); line(-.45f, -.65f, 1f, -.65f)
            line(1f, -.65f, .55f, .65f); line(.55f, .65f, -.9f,.65f)
        }
        DialRole.Sessions -> {
            drawRect(ink, face - Offset(q,q), Size(q*2,q*2), style=Stroke(pen))
            line(0f,-1f,0f,1f); line(-1f,0f,1f,0f)
        }
    }
    val theta = (-95f + angle) * PI.toFloat()/180f
    val marker = Offset(cos(theta),sin(theta))
    drawLine(KeyCapColors.escape.faceTop, face+marker*r*.50f, face+marker*r*.76f, 2.dp.toPx(),androidx.compose.ui.graphics.StrokeCap.Round)
}

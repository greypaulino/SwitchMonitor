package com.greypaulino.switchmonitor.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import com.greypaulino.switchmonitor.ui.theme.*
import kotlin.math.PI
import kotlin.math.sin

/** A line drawing of the desk: someone sits at it, gets up and walks away, and comes back. [here] null: nothing is watched. */
@Composable
fun DeskScene(here: Boolean?, modifier: Modifier = Modifier) {
    val away by animateFloatAsState(if (here == false) 1f else 0f, tween(2200, easing = LinearEasing), label = "away")
    // Which way the walker looks: the way the last change takes them, kept while they walk.
    val leaving = remember { mutableStateOf(false) }
    if (here != null) leaving.value = !here
    val breath by rememberInfiniteTransition(label = "breath")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(2600), RepeatMode.Reverse), label = "breath")
    Canvas(modifier) {
        // Drawn on a 200 x 120 board, centred.
        val u = minOf(size.width / 200f, size.height / 120f)
        val left = (size.width - 200f * u) / 2
        fun p(x: Float, y: Float) = Offset(left + x * u, y * u)
        fun line(a: Offset, b: Offset, color: Color) = drawLine(color, a, b, strokeWidth = 2.4f * u, cap = StrokeCap.Round)
        furniture(::p, ::line, u, if (here == null) Line else Muted)
        if (here != null && away < 0.999f) walker(::p, ::line, u, away, leaving.value, breath)
    }
}

private fun DrawScope.furniture(p: (Float, Float) -> Offset, line: (Offset, Offset, Color) -> Unit, u: Float, c: Color) {
    line(p(8f, 112f), p(192f, 112f), Line)                                       // floor
    line(p(98f, 72f), p(152f, 72f), c); line(p(146f, 72f), p(146f, 112f), c)      // desk
    line(p(108f, 72f), p(108f, 112f), c)
    line(p(126f, 34f), p(150f, 34f), c); line(p(126f, 56f), p(150f, 56f), c)      // monitor
    line(p(126f, 34f), p(126f, 56f), c); line(p(150f, 34f), p(150f, 56f), c)
    line(p(138f, 56f), p(138f, 70f), c)
    line(p(58f, 54f), p(62f, 86f), c); line(p(62f, 86f), p(86f, 86f), c)          // chair
    line(p(74f, 86f), p(74f, 106f), c); line(p(64f, 112f), p(74f, 106f), c); line(p(84f, 112f), p(74f, 106f), c)
}

// Joints: head, neck, hip, elbow, hand, knee, foot, other knee, other foot.
private val sitting = listOf(74f to 36f, 72f to 47f, 70f to 82f, 80f to 66f, 100f to 70f, 92f to 84f, 94f to 110f, 90f to 86f, 88f to 110f)
private val standing = listOf(96f to 26f, 96f to 37f, 96f to 72f, 98f to 54f, 100f to 68f, 97f to 92f, 98f to 112f, 95f to 92f, 94f to 112f)

private fun DrawScope.walker(p: (Float, Float) -> Offset, line: (Offset, Offset, Color) -> Unit, u: Float, away: Float, leaving: Boolean, breath: Float) {
    val rise = (away / 0.3f).coerceIn(0f, 1f)          // first they stand up
    val walk = ((away - 0.3f) / 0.7f).coerceIn(0f, 1f)   // then they walk off, behind the chair
    val swing = sin(walk * 6f * PI).toFloat() * 9f * (if (walk > 0f) 1f else 0f)
    val color = lerp(Text, Text.copy(alpha = 0f), ((walk - 0.6f) / 0.4f).coerceIn(0f, 1f))
    val j = sitting.indices.map { i ->
        var x = sitting[i].first + (standing[i].first - sitting[i].first) * rise
        var y = sitting[i].second + (standing[i].second - sitting[i].second) * rise
        // Walking off to the left: turned to face that way when leaving; coming back they face the desk.
        if (i == 6) x += swing
        if (i == 8) x -= swing
        if (i == 5) x += swing / 2
        if (i == 7) x -= swing / 2
        if (i == 4) x -= swing / 2
        if (i <= 1 && rise == 0f) y -= breath * 1.4f
        val turned = if (leaving && walk > 0f) 2 * 96f - x else x
        p(turned - walk * 90f, y)
    }
    drawCircle(color, 9f * u, j[0], style = Stroke(2.4f * u))
    line(j[1], j[2], color)
    line(j[1], j[3], color); line(j[3], j[4], color)
    line(j[2], j[5], color); line(j[5], j[6], color)
    line(j[2], j[7], color); line(j[7], j[8], color)
}

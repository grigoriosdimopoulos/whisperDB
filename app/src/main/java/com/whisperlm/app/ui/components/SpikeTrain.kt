package com.whisperlm.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.theme.Ink
import kotlin.math.exp

/**
 * A row of numbers as a nerve cell would report them: a quiet line with an action
 * potential for every value, the higher the more there was.
 *
 * @param values 0 to 1
 */
@Composable
fun SpikeTrain(values: List<Float>, modifier: Modifier = Modifier, color: Color = Ink.Teal, description: String = "") {
    val drawn = remember { Animatable(0f) }
    LaunchedEffect(values) {
        drawn.snapTo(0f)
        drawn.animateTo(1f, tween(1_500, 150, FastOutSlowInEasing))
    }
    val pulse = rememberPulse(6_500)
    Spacer(
        modifier.semantics { contentDescription = description }.drawWithCache {
            val line = Path()
            val slot = size.width / values.size.coerceAtLeast(1)
            val rest = size.height * 0.80f
            val high = size.height * 0.72f
            val per = 22
            for (i in 0..values.size * per) {
                val x = slot * i / per
                var y = rest
                // The shape of an action potential: up at once, down again, a little too far, back to rest.
                for (k in values.indices) {
                    val v = values[k]
                    if (v <= 0f) continue
                    val t = (x / slot - k - 0.42f) / 0.20f
                    if (t < -4 || t > 9) continue
                    y -= v * high * (exp(-t * t * 1.9f) - 0.15f * exp(-(t - 2.6f) * (t - 2.6f) * 0.5f))
                }
                if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
            }
            val area = Path().apply {
                addPath(line)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            val measure = PathMeasure().apply { setPath(line, false) }
            val piece = Path()
            val fill = Brush.verticalGradient(listOf(color.copy(alpha = 0.26f), Color.Transparent), 0f, size.height)
            val thin = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val wide = Stroke(6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            onDrawBehind {
                val shown = drawn.value
                piece.rewind()
                measure.getSegment(0f, measure.length * shown, piece, true)
                if (shown >= 1f) drawPath(area, fill)
                drawPath(piece, color.copy(alpha = 0.16f), style = wide, blendMode = BlendMode.Plus)
                drawPath(piece, color, style = thin)
                val t = if (shown < 1f) shown else pulse()
                val at = measure.getPosition(measure.length * t)
                if (at != Offset.Unspecified) {
                    halo(at, 13.dp.toPx(), color)
                    drawCircle(Color.White, 2.2.dp.toPx(), at)
                }
            }
        },
    )
}

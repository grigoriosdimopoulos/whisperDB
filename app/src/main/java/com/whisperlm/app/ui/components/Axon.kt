package com.whisperlm.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.theme.Ink
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max

/**
 * Progress as a nerve shows it: a myelinated axon. The signal does not crawl along
 * it, it leaps from one gap of the sheath to the next.
 *
 * @param fraction null while nobody knows how long it takes
 */
@Composable
fun AxonProgress(fraction: Float?, modifier: Modifier = Modifier, color: Color = Ink.Gold, thickness: Dp = 6.dp) {
    val pulse = rememberPulse(1_700)
    val shown by animateFloatAsState(fraction ?: 0f, spring(stiffness = 60f), label = "progress")
    Canvas(
        modifier.fillMaxWidth().height(thickness * 3).semantics {
            progressBarRangeInfo = if (fraction == null) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
        },
    ) {
        val t = thickness.toPx()
        val gap = t * 0.9f
        val count = max(4, floor((size.width + gap) / (t * 4.6f + gap)).toInt())
        val length = (size.width - gap * (count - 1)) / count
        val y = center.y
        // The bare axon that shows in the gaps.
        drawLine(color.copy(alpha = 0.35f), Offset(0f, y), Offset(size.width, y), t * 0.28f)

        val lit = shown * count
        // Leaps: rests in a gap, then is at the next one almost at once.
        val run = pulse() * (count + 2) - 1
        val leap = floor(run) + (run - floor(run)).let { it * it * it * (it * (it * 6 - 15) + 10) }
        for (i in 0 until count) {
            val x = i * (length + gap)
            val on = if (fraction == null) 0f else (lit - i).coerceIn(0f, 1f)
            val near = exp(-(leap - i - 0.5f).let { it * it } * 1.6f)
            val glow = if (fraction == null || i < lit) near else 0f
            segment(x, y, length, t, color.copy(alpha = 0.13f))
            if (on > 0f) segment(x, y, length * on, t, color.copy(alpha = 0.62f))
            if (glow > 0.02f) {
                segment(x, y, if (fraction == null) length else length * on, t, lerpColor(color, Color.White, 0.5f).copy(alpha = glow * 0.85f))
                halo(Offset(x + length / 2, y), t * 5f, color.copy(alpha = glow * 0.45f))
            }
        }
        if (fraction != null && shown > 0.001f && shown < 0.999f) {
            val head = floor(lit) * (length + gap) + (lit - floor(lit)) * length
            halo(Offset(head, y), t * 3.2f, color)
            drawCircle(Color.White, t * 0.42f, Offset(head, y))
        }
    }
}

private fun DrawScope.segment(x: Float, y: Float, length: Float, thickness: Float, color: Color) {
    if (length <= 0f) return
    drawRoundRect(color, Offset(x, y - thickness / 2), Size(length, thickness), CornerRadius(thickness / 2))
}

/** Soft light around a point. */
internal fun DrawScope.halo(at: Offset, radius: Float, color: Color) {
    if (radius <= 0.5f || color.alpha <= 0.003f) return
    drawCircle(
        Brush.radialGradient(0f to color, 0.35f to color.copy(alpha = color.alpha * 0.38f), 1f to color.copy(alpha = 0f), center = at, radius = radius),
        radius, at, blendMode = BlendMode.Plus,
    )
}

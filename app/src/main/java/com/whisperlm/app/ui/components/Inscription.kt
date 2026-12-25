package com.whisperlm.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.theme.Ink

/**
 * A heading that is not printed but cut by signals running through it, and that
 * stays alive afterwards. [text] is written in Greek capitals.
 */
@Composable
fun Inscription(
    text: String,
    height: Dp,
    modifier: Modifier = Modifier,
    description: String = text,
    color: Color = Ink.Gold,
    weight: Float = 0.055f,
    spacing: Float = 0.34f,
    drawMillis: Int = 900,
    delayMillis: Int = 0,
    alive: Boolean = true,
) {
    val word = remember(text, spacing) { StrokeWord(text, spacing) }
    val drawn = remember(text) { Animatable(0f) }
    LaunchedEffect(text) { drawn.animateTo(1f, tween(drawMillis, delayMillis, LinearEasing)) }
    val signal = if (alive) {
        val transition = rememberInfiniteTransition(label = "inscription")
        transition.animateFloat(0f, 1f, infiniteRepeatable(tween(6_500, easing = LinearEasing), RepeatMode.Restart), label = "signal")
    } else {
        null
    }
    val margin = 0.16f
    Canvas(
        modifier
            .size(height * (word.width + 2 * margin), height * (1 + 2 * margin))
            .semantics {
                contentDescription = description
                heading()
            },
    ) {
        val unit = size.height / (1 + 2 * margin)
        withTransform({
            translate(margin * unit, margin * unit)
            scale(unit, unit, Offset.Zero)
        }) { drawWord(word, drawn.value, signal?.value ?: -1f, color, weight) }
    }
}

/** Light around the lines: many thin veils look soft where two would show an edge. */
private val GLOW = listOf(8.4f to 0.022f, 6.8f to 0.026f, 5.3f to 0.032f, 4f to 0.042f, 2.9f to 0.06f, 1.9f to 0.10f)

/** Draws in units of the letter height. */
internal fun DrawScope.drawWord(word: StrokeWord, drawn: Float, signal: Float, color: Color, weight: Float) {
    val piece = Path()
    fun trace(measure: androidx.compose.ui.graphics.PathMeasure, from: Float, to: Float, color: Color, width: Float) {
        piece.rewind()
        if (!measure.getSegment(from, to, piece, true)) return
        drawPath(piece, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    val pale = lerpColor(color, Color.White, 0.55f)
    for (stroke in word.strokes) {
        val t = ((drawn - stroke.from) / (stroke.to - stroke.from)).coerceIn(0f, 1f)
        if (t <= 0f) continue
        val end = stroke.length * t
        for ((width, alpha) in GLOW) trace(stroke.measure, 0f, end, color.copy(alpha = alpha), weight * width)
        trace(stroke.measure, 0f, end, color.copy(alpha = 0.92f), weight)
        // The spark that is cutting right now.
        if (t < 1f) spark(stroke.measure.getPosition(end), pale, weight * 5f)

        if (signal >= 0 && drawn >= 1f) {
            // Now and then an action potential passes through the whole word.
            val head = (signal * 2.2f - stroke.from) / (stroke.to - stroke.from)
            if (head > 0f && head < 1.9f) {
                val a = ((head - 0.55f).coerceIn(0f, 1f)) * stroke.length
                val b = head.coerceIn(0f, 1f) * stroke.length
                if (b > a) {
                    trace(stroke.measure, a, b, pale.copy(alpha = 0.28f), weight * 3f)
                    trace(stroke.measure, a, b, pale, weight * 1.05f)
                }
                if (head < 1f) spark(stroke.measure.getPosition(b), pale, weight * 3.6f)
            }
        }
    }
    for (ring in word.rings) {
        val t = ((drawn - ring.appears) / 0.12f).coerceIn(0f, 1f)
        if (t <= 0f) continue
        val pop = 1f + 0.6f * (1 - t)
        drawCircle(Ink.Void, weight * 1.05f * t * pop, ring.at)
        drawCircle(color, weight * 1.25f * t * pop, ring.at, style = Stroke(weight * 0.62f))
        if (t < 1f) spark(ring.at, pale, weight * 5f * (1 - t))
    }
}

private fun DrawScope.spark(at: Offset, color: Color, radius: Float) {
    if (radius <= 0f || !at.x.isFinite()) return
    drawCircle(
        Brush.radialGradient(listOf(color.copy(alpha = 0.9f), color.copy(alpha = 0.25f), Color.Transparent), at, radius), radius, at, blendMode = BlendMode.Plus,
    )
}

internal fun lerpColor(a: Color, b: Color, t: Float): Color = androidx.compose.ui.graphics.lerp(a, b, t)

/** The name of the app. */
@Composable
fun Logo(height: Dp = 22.dp, modifier: Modifier = Modifier, drawMillis: Int = 1_100, delayMillis: Int = 0) =
    Inscription("ΜΝΗΜΗ", height, modifier, description = "Μνήμη", drawMillis = drawMillis, delayMillis = delayMillis)

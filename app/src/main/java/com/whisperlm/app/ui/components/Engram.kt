package com.whisperlm.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.theme.Ink
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/** Fewer or more bars than there were: always the loudest moment of each stretch. */
internal fun resample(levels: List<Float>, count: Int): FloatArray {
    if (levels.isEmpty() || count <= 0) return FloatArray(max(0, count)) { 0.06f }
    return FloatArray(count) { i ->
        val from = i * levels.size / count
        val to = max(from + 1, (i + 1) * levels.size / count)
        var top = 0f
        for (k in from until minOf(to, levels.size)) top = max(top, levels[k])
        // Quiet conversations should be seen as well as loud ones.
        top.pow(0.75f).coerceIn(0.05f, 1f)
    }
}

/**
 * The trace a conversation leaves: its loudness bent into a circle. No two look the
 * same, so a memory can be recognised by it.
 *
 * @param progress how much of it has been understood; null when all of it is
 */
@Composable
fun Engram(waveform: List<Float>, colors: List<Color>, size: Dp, modifier: Modifier = Modifier, progress: (() -> Float)? = null, alive: Boolean = false) {
    val bars = remember(waveform) { resample(waveform, 56) }
    val pulse = if (alive || progress != null) rememberPulse(2_600) else null
    val palette = colors.ifEmpty { listOf(Ink.Violet, Ink.Teal) }
    Canvas(modifier.size(size)) {
        val inner = this.size.minDimension * 0.20f
        val room = this.size.minDimension * 0.5f - inner - 1.dp.toPx()
        val width = (2 * PI.toFloat() * inner / bars.size * 0.62f).coerceAtLeast(1.1.dp.toPx())
        val done = progress?.invoke() ?: 1f
        val scan = pulse?.invoke() ?: -1f
        halo(center, inner * 2.1f, palette.first().copy(alpha = 0.32f))
        for (i in bars.indices) {
            val at = i / bars.size.toFloat()
            val angle = at * 2 * PI.toFloat() - PI.toFloat() / 2
            val direction = Offset(cos(angle), sin(angle))
            val blend = at * palette.size
            val color = lerpColor(palette[blend.toInt() % palette.size], palette[(blend.toInt() + 1) % palette.size], blend - blend.toInt())
            val known = at < done
            val near = if (scan < 0) 0f else (1 - ((scan - at + 1) % 1f) * 5f).coerceIn(0f, 1f)
            val length = room * bars[i] * (if (known) 1f else 0.45f) + room * 0.12f * near
            drawLine(
                lerpColor(color, Color.White, 0.55f * near).copy(alpha = if (known) 0.95f else 0.28f + 0.6f * near),
                center + direction * inner, center + direction * (inner + length), width, StrokeCap.Round,
            )
        }
        drawCircle(palette.first(), inner * 0.34f, center)
        drawCircle(Ink.Void, inner * 0.16f, center)
    }
}

/**
 * The same trace as a line in time, for moving to a place in it.
 *
 * @param position where the voice is now, 0 to 1
 * @param colorAt who speaks at a place, if known
 */
@Composable
fun SignalTrack(
    waveform: List<Float>,
    position: () -> Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    colorAt: (Float) -> Color = { Ink.Gold },
    description: String = "Θέση στην ηχογράφηση",
) {
    val seek by rememberUpdatedState(onSeek)
    val haptics = LocalHaptics.current
    Canvas(
        modifier
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(position().coerceIn(0f, 1f), 0f..1f)
                setProgress {
                    seek(it.coerceIn(0f, 1f))
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    haptics.tick()
                    seek((down.position.x / size.width).coerceIn(0f, 1f))
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        if (change.position != change.previousPosition) seek((change.position.x / size.width).coerceIn(0f, 1f))
                        change.consume()
                    }
                }
            },
    ) {
        val step = 4.6.dp.toPx()
        val count = max(8, (size.width / step).toInt())
        val bars = resample(waveform, count)
        val gap = size.width / count
        val width = gap * 0.52f
        val head = position().coerceIn(0f, 1f) * size.width
        for (i in 0 until count) {
            val x = (i + 0.5f) * gap
            val near = (1 - kotlin.math.abs(x - head) / (gap * 5)).coerceIn(0f, 1f)
            val h = size.height * (0.10f + 0.80f * bars[i]) * (1 + 0.16f * near)
            val color = colorAt(x / size.width)
            drawLine(
                if (x <= head) lerpColor(color, Color.White, 0.35f * near) else color.copy(alpha = 0.26f + 0.3f * near),
                Offset(x, center.y - h / 2), Offset(x, center.y + h / 2), width, StrokeCap.Round,
            )
        }
        halo(Offset(head, center.y), size.height * 0.55f, Ink.Gold.copy(alpha = 0.5f))
        drawLine(Ink.PaleGold, Offset(head, size.height * 0.02f), Offset(head, size.height * 0.98f), 1.6.dp.toPx(), StrokeCap.Round)
        drawCircle(Ink.PaleGold, 3.4.dp.toPx(), Offset(head, size.height * 0.02f + 3.4.dp.toPx() / 2))
    }
}

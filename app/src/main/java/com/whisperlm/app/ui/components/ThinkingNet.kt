package com.whisperlm.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.theme.Ink
import kotlin.math.max

private val NODES = listOf(
    Offset(0.06f, 0.52f), Offset(0.27f, 0.17f), Offset(0.25f, 0.84f), Offset(0.49f, 0.47f), Offset(0.68f, 0.13f), Offset(0.70f, 0.86f), Offset(0.94f, 0.48f),
)
private val EDGES = listOf(0 to 1, 0 to 2, 1 to 3, 2 to 3, 1 to 4, 3 to 4, 3 to 5, 2 to 5, 4 to 6, 5 to 6, 3 to 6)
private val STARTS = floatArrayOf(0f, 0.12f, 0.26f, 0.38f, 0.30f, 0.52f, 0.56f, 0.42f, 0.70f, 0.78f, 0.62f)

/** Seven cells passing a thought along, from the question on the left to the answer on the right. */
@Composable
fun ThinkingNet(modifier: Modifier = Modifier, color: Color = Ink.Gold, hurry: Float = 1f) {
    val pulse = rememberPulse((2_100 / hurry).toInt())
    Canvas(modifier) {
        val at = NODES.map { Offset(it.x * size.width, it.y * size.height) }
        val r = size.minDimension * 0.075f
        val lit = FloatArray(NODES.size)
        val time = pulse()
        for ((i, edge) in EDGES.withIndex()) {
            val (a, b) = edge
            drawLine(color.copy(alpha = 0.22f), at[a], at[b], 1.1.dp.toPx())
            // Every signal takes a quarter of the round; then its target stays lit for a moment.
            val t = ((time - STARTS[i] + 1) % 1f) / 0.24f
            if (t < 1f) {
                val head = at[a] + (at[b] - at[a]) * t
                val tail = at[a] + (at[b] - at[a]) * max(0f, t - 0.4f)
                drawLine(lerpColor(color, Color.White, 0.4f), tail, head, 1.7.dp.toPx(), StrokeCap.Round, blendMode = BlendMode.Plus)
                halo(head, r * 2.4f, color.copy(alpha = 0.75f))
                lit[a] = max(lit[a], 1 - t * 1.4f)
            } else if (t < 2.4f) {
                lit[b] = max(lit[b], 1 - (t - 1) / 1.4f)
            }
        }
        for (i in at.indices) {
            val on = lit[i]
            halo(at[i], r * (2f + 2.6f * on), color.copy(alpha = 0.12f + 0.7f * on))
            drawCircle(lerpColor(color.copy(alpha = 0.55f), Color.White, on * 0.8f), r * (0.72f + 0.45f * on), at[i])
        }
    }
}

package com.whisperlm.app.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * What scrolls goes out softly at the edges. It is gone where a bar or the clock of
 * the phone is, so that two texts are never on top of each other.
 *
 * @param top how far from the upper edge everything is fully there
 * @param topGone how far from the upper edge nothing is left; the same for the lower edge
 */
fun Modifier.fadingEdges(top: Dp, bottom: Dp, topGone: Dp = 0.dp, bottomGone: Dp = 0.dp): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
        val above = top.toPx()
        val below = bottom.toPx()
        val end = size.height
        val upper = Brush.verticalGradient(0f to Color.Transparent, topGone.toPx() / above.coerceAtLeast(1f) to Color.Transparent, 1f to Color.Black, startY = 0f, endY = above)
        val lower = Brush.verticalGradient(0f to Color.Black, 1 - bottomGone.toPx() / below.coerceAtLeast(1f) to Color.Transparent, 1f to Color.Transparent, startY = end - below, endY = end)
        onDrawWithContent {
            drawContent()
            if (above > 0) drawRect(upper, size = Size(size.width, above), blendMode = BlendMode.DstIn)
            if (below > 0) drawRect(lower, Offset(0f, end - below), Size(size.width, below), blendMode = BlendMode.DstIn)
        }
    }

package com.whisperlm.app.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.theme.Ink
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow

/** The little bit of Markdown that language models like to use. */
fun richText(text: String): AnnotatedString = buildAnnotatedString {
    text.trim().lines().forEachIndexed { n, raw ->
        if (n > 0) append('\n')
        var line = raw.trimEnd()
        val indent = line.length - line.trimStart().length
        line = line.trimStart()
        var bold = false
        when {
            line.startsWith("#") -> {
                line = line.trimStart('#').trimStart()
                bold = true
            }
            line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ") -> {
                append("  ".repeat(indent / 2))
                append("•  ")
                line = line.drop(2).trimStart()
            }
        }
        val parts = line.split("**")
        parts.forEachIndexed { i, part ->
            // A lone ** at the end belongs to a word that is still being written.
            if (bold || i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Ink.PaleGold)) { append(part) } else append(part)
        }
    }
}

/**
 * Text that a signal writes: it flows at an even pace however unevenly the words
 * arrive, with a light at the place where it is being written.
 *
 * @param live false for text that was there before; it is simply shown
 */
@Composable
fun FlowingText(text: AnnotatedString, live: Boolean, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyLarge, color: Color = Ink.Text) {
    var front by remember { mutableFloatStateOf(if (live) 0f else Float.MAX_VALUE) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val length by rememberUpdatedState(text.length)
    LaunchedEffect(Unit) {
        if (!live) return@LaunchedEffect
        var last = 0L
        while (true) {
            if (front >= length) {
                last = 0L
                snapshotFlow { length }.first { it > front }
            }
            withFrameNanos { now ->
                val dt = if (last == 0L) 0.016f else ((now - last) / 1e9f).coerceAtMost(0.1f)
                last = now
                // The further the words are ahead, the faster it follows.
                front = min(length.toFloat(), front + max(26f, (length - front) * 3.2f) * dt)
            }
        }
    }
    Text(
        text, color = color, style = style, onTextLayout = { layout = it },
        modifier = modifier
            .graphicsLayer { compositingStrategy = if (front < length) CompositingStrategy.Offscreen else CompositingStrategy.Auto }
            .drawWithContent {
                drawContent()
                val lines = layout ?: return@drawWithContent
                if (front >= length || lines.layoutInput.text.isEmpty()) return@drawWithContent
                val last = lines.layoutInput.text.length
                val at = front.toInt().coerceIn(0, last)
                val line = lines.getLineForOffset(at)
                val here = lines.getHorizontalPosition(at, true)
                val next = if (at < last && lines.getLineForOffset(at + 1) == line) lines.getHorizontalPosition(at + 1, true) else here
                val x = here + (next - here) * (front - at)
                val top = lines.getLineTop(line)
                val bottom = lines.getLineBottom(line)
                val veil = 46.dp.toPx()
                if (bottom < size.height) drawRect(Color.Black, Offset(0f, bottom), Size(size.width, size.height - bottom), blendMode = BlendMode.Clear)
                drawRect(
                    Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), x - veil, x), Offset(0f, top), Size(size.width, bottom - top), blendMode = BlendMode.DstIn,
                )
                val tip = Offset(x - veil * 0.30f, (top + bottom) / 2)
                halo(tip, 15.dp.toPx(), Ink.Gold.copy(alpha = 0.75f))
                drawCircle(Color.White, 1.9.dp.toPx(), tip)
            },
    )
}

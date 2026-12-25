package com.whisperlm.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.theme.Ink

private val PanelShape = RoundedCornerShape(24.dp)

/** A pane of dark glass in front of the brain, with light caught on its upper edge. */
@Composable
fun Glass(
    modifier: Modifier = Modifier,
    shape: Shape = PanelShape,
    color: Color = Ink.Panel,
    accent: Color = Color.White,
    content: @Composable BoxScope.() -> Unit,
) {
    val edge = remember(accent) {
        Brush.verticalGradient(listOf(accent.copy(alpha = if (accent == Color.White) 0.20f else 0.55f), accent.copy(alpha = if (accent == Color.White) 0.05f else 0.18f)))
    }
    val sheen = remember { Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.055f), Color.Transparent)) }
    Box(modifier.clip(shape).background(color).background(sheen).border(1.dp, edge, shape), content = content)
}

/** A signal that runs around the edge of something that is waiting for its turn or is alive right now. */
fun Modifier.signalEdge(color: Color, corner: Dp, phase: () -> Float, width: Dp = 1.6.dp, length: Float = 0.22f): Modifier = drawWithCache {
    val outline = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(corner.toPx().coerceAtMost(size.minDimension / 2)))) }
    val measure = PathMeasure().apply { setPath(outline, true) }
    val piece = Path()
    onDrawWithContent {
        drawContent()
        val total = measure.length
        val head = phase() * total
        val steps = 12
        for (i in 0 until steps) {
            val from = head - total * length * (i + 1) / steps
            val to = head - total * length * i / steps
            piece.rewind()
            if (from < 0) {
                measure.getSegment(total + from, minOf(total, total + to), piece, true)
                if (to > 0) measure.getSegment(0f, to, piece, true)
            } else {
                measure.getSegment(from, to, piece, true)
            }
            val strength = 1f - i / steps.toFloat()
            val cap = if (i == 0) StrokeCap.Round else StrokeCap.Butt
            drawPath(piece, color.copy(alpha = 0.10f * strength), style = Stroke(width.toPx() * 7f, cap = StrokeCap.Butt), blendMode = BlendMode.Plus)
            drawPath(piece, color.copy(alpha = 0.18f * strength), style = Stroke(width.toPx() * 3.6f, cap = StrokeCap.Butt), blendMode = BlendMode.Plus)
            drawPath(piece, color.copy(alpha = strength), style = Stroke(width.toPx(), cap = cap))
        }
    }
}

/** 0 to 1, again and again. Read it only while drawing. */
@Composable
fun rememberPulse(millis: Int): () -> Float {
    val transition = rememberInfiniteTransition(label = "pulse")
    val value = transition.animateFloat(0f, 1f, infiniteRepeatable(tween(millis, easing = LinearEasing)), label = "pulse")
    return remember(value) { { value.value } }
}

enum class ButtonStyle { Signal, Quiet, Danger }

@Composable
fun InkButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    style: ButtonStyle = ButtonStyle.Signal,
    enabled: Boolean = true,
) {
    val shape = CircleShape
    val accent = when (style) {
        ButtonStyle.Signal -> Ink.Gold
        ButtonStyle.Quiet -> Ink.Soft
        ButtonStyle.Danger -> Ink.Coral
    }
    val content = if (style == ButtonStyle.Quiet) Ink.Text else accent
    val fill = remember(style) {
        when (style) {
            ButtonStyle.Quiet -> Brush.verticalGradient(listOf(Color(0x29FFFFFF), Color(0x14FFFFFF)))
            else -> Brush.verticalGradient(listOf(accent.copy(alpha = 0.30f), accent.copy(alpha = 0.12f)))
        }
    }
    Row(
        modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .touchable(shape, enabled = enabled, glow = accent, onClick = onClick)
            .background(Ink.Panel)
            .background(fill)
            .border(1.dp, Brush.verticalGradient(listOf(accent.copy(alpha = 0.75f), accent.copy(alpha = 0.25f))), shape)
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = 22.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = content)
            Spacer(Modifier.width(10.dp))
        }
        Text(text, color = content, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A round button that holds one symbol. */
@Composable
fun GlyphButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Ink.Text,
    size: Dp = 44.dp,
    glyphSize: Dp = 22.dp,
    framed: Boolean = false,
    enabled: Boolean = true,
) {
    Box(
        modifier
            .size(size)
            .touchable(CircleShape, enabled = enabled, onClick = onClick)
            .then(if (framed) Modifier.background(Ink.Panel).border(1.dp, Ink.Line, CircleShape) else Modifier)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(glyphSize), tint = if (enabled) tint else tint.copy(alpha = 0.35f))
    }
}

/** A small label that can be chosen. */
@Composable
fun InkChip(
    text: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    icon: ImageVector? = null,
    accent: Color = Ink.Gold,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val shape = CircleShape
    val background by animateColorAsState(if (selected) accent.copy(alpha = 0.20f) else Ink.Panel, label = "chip")
    val edge by animateColorAsState(if (selected) accent.copy(alpha = 0.75f) else Ink.Line, label = "edge")
    val content by animateColorAsState(if (selected) lerpColor(accent, Color.White, 0.35f) else Ink.Soft, label = "content")
    Row(
        modifier
            .then(if (onClick != null) Modifier.touchable(shape, glow = accent, onClick = onClick) else Modifier.clip(shape))
            .background(background)
            .border(1.dp, edge, shape)
            .defaultMinSize(minHeight = 34.dp)
            .padding(start = if (leading != null) 6.dp else 13.dp, end = 13.dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        if (icon != null) Icon(icon, null, Modifier.size(16.dp), tint = content)
        Text(text, color = content, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A line of text to fill in. The edge lights up while it is being written in. */
@Composable
fun InkField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    padding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 13.dp),
) {
    var focused by remember { mutableStateOf(false) }
    val edge by animateColorAsState(if (focused) Ink.Gold.copy(alpha = 0.7f) else Ink.Line, label = "edge")
    val shape = RoundedCornerShape(18.dp)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label != null) Text(label, Modifier.padding(start = 4.dp), color = Ink.Faint, style = MaterialTheme.typography.labelMedium)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label ?: placeholder },
            textStyle = textStyle.copy(color = Ink.Text),
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            cursorBrush = SolidColor(Ink.Gold),
            visualTransformation = VisualTransformation.None,
            decorationBox = { field ->
                Row(
                    Modifier.clip(shape).background(Ink.Panel).border(1.dp, edge, shape).padding(padding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = if (focused) Ink.Gold else Ink.Faint)
                    Box(Modifier.weight(1f)) {
                        if (value.isEmpty()) Text(placeholder, color = Ink.Faint, style = textStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                    trailing?.invoke()
                }
            },
        )
    }
}

/** Two or more choices of which one is taken; the light slides to it. */
@Composable
fun <T> Choice(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.clip(CircleShape).background(Ink.Panel).border(1.dp, Ink.Line, CircleShape).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((value, text) in options) {
            val on = value == selected
            val background by animateColorAsState(if (on) Ink.Gold.copy(alpha = 0.22f) else Color.Transparent, label = "choice")
            val content by animateColorAsState(if (on) Ink.PaleGold else Ink.Faint, label = "choice text")
            Box(
                Modifier.weight(1f).touchable(CircleShape, role = Role.RadioButton) { onSelect(value) }.background(background).padding(vertical = 9.dp, horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) { Text(text, color = content, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** A title in stone letters with a line of explanation. */
@Composable
fun SectionTitle(
    inscription: String, caption: String, modifier: Modifier = Modifier, height: Dp = 17.dp, title: Modifier = Modifier, trailing: @Composable () -> Unit = {},
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Inscription(inscription, height, title, drawMillis = 700)
            Text(caption, Modifier.padding(start = 3.dp), color = Ink.Soft, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

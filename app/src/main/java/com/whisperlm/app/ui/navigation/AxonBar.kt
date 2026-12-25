package com.whisperlm.app.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.LocalHaptics
import com.whisperlm.app.ui.components.halo
import com.whisperlm.app.ui.components.lerpColor
import com.whisperlm.app.ui.components.membrane
import com.whisperlm.app.ui.components.rememberPulse
import com.whisperlm.app.ui.components.touchable
import com.whisperlm.app.ui.theme.Ink
import com.whisperlm.app.ui.theme.InscriptionFont
import kotlin.math.PI
import kotlin.math.sin

enum class Tab(val route: String, val label: String, val meaning: String, val icon: ImageVector) {
    Oracle("oracle", "Μαντεῖον", "Συζήτηση με τη μνήμη σου", Glyphs.Oracle),
    Dialogues("dialogues", "Διάλογοι", "Οι συνομιλίες σου", Glyphs.Dialogues),
    Hearing("hearing", "Ἀκοή", "Ηχογράφηση", Glyphs.Mic),
    People("people", "Πρόσωπα", "Οι άνθρωποί σου", Glyphs.People),
    Self("self", "Ἐγώ", "Εσύ και οι ρυθμίσεις", Glyphs.Self),
}

/** What happens elsewhere while another screen is open; the bar shows it. */
class BarSignals(
    val recording: Boolean = false,
    val level: () -> Float = { 0f },
    /** Progress of the recording that is being understood right now, or null. */
    val processing: Float? = null,
    val thinking: Boolean = false,
)

val BarHeight = 86.dp
val RailWidth = 96.dp

/**
 * The way between the five parts of the app: a nerve with five cells on it. Choosing
 * one sends a signal along the nerve, and the chosen cell fires when it arrives.
 */
@Composable
fun AxonBar(selected: Tab, onSelect: (Tab) -> Unit, signals: BarSignals, modifier: Modifier = Modifier, vertical: Boolean = false) {
    val tabs = Tab.entries
    var from by remember { mutableIntStateOf(selected.ordinal) }
    var to by remember { mutableIntStateOf(selected.ordinal) }
    val travel = remember { Animatable(1f) }
    val burst = remember { Animatable(1f) }
    val haptics = LocalHaptics.current
    LaunchedEffect(selected) {
        if (selected.ordinal == to) return@LaunchedEffect
        from = to
        to = selected.ordinal
        burst.snapTo(1f)
        travel.snapTo(0f)
        travel.animateTo(1f, tween(330, easing = FastOutSlowInEasing))
        haptics.click()
        burst.snapTo(0f)
        burst.animateTo(1f, tween(700, easing = LinearOutSlowInEasing))
    }
    val lit = tabs.map { tab ->
        animateFloatAsState(
            if (tab == selected) 1f else 0f, if (tab == selected) spring(0.55f, 260f, 0.001f) else tween(260), label = tab.route,
        )
    }
    val sway = rememberPulse(7_000)

    val nodes: @Composable (Modifier) -> Unit = { each ->
        for (tab in tabs) {
            Node(tab, tab == selected, lit[tab.ordinal], signals.recording, vertical, each.semantics { this.selected = tab == selected }) { onSelect(tab) }
        }
    }
    Box(modifier.then(if (vertical) Modifier.width(RailWidth).fillMaxHeight() else Modifier.fillMaxWidth().height(BarHeight)).selectableGroup()) {
        Canvas(Modifier.fillMaxSize()) {
            val slot = (if (vertical) size.height else size.width) / tabs.size
            val line = if (vertical) size.width / 2 else CENTER.toPx()
            val time = sway() * 2 * PI.toFloat()
            // A point of the nerve, at a distance from its beginning.
            fun at(d: Float): Offset {
                val length = slot * tabs.size
                val swing = 2.6.dp.toPx() * sin(d / length * 13f + time) * sin(PI.toFloat() * (d / slot))
                val rest = if (vertical) line - 10.dp.toPx() * 0 else line
                return if (vertical) Offset(rest + swing, d + VERTICAL_SHIFT.toPx()) else Offset(d, rest + swing)
            }
            drawNerve(::at, slot, tabs.size)
            if (travel.value < 1f) {
                drawTravel(::at, (from + 0.5f) * slot, (to + 0.5f) * slot, travel.value)
            }
            for (tab in tabs) drawNode(at((tab.ordinal + 0.5f) * slot), tab, lit[tab.ordinal].value, signals, sway(), if (tab.ordinal == to) burst.value else 1f)
        }
        if (vertical) Column(Modifier.fillMaxSize()) { nodes(Modifier.weight(1f).fillMaxWidth()) } else Row(Modifier.fillMaxSize()) { nodes(Modifier.weight(1f).fillMaxHeight()) }
    }
}

private val CENTER = 34.dp
private val VERTICAL_SHIFT = (-9).dp
private fun radius(tab: Tab): Dp = if (tab == Tab.Hearing) 25.dp else 20.dp

private fun DrawScope.drawNerve(at: (Float) -> Offset, slot: Float, count: Int) {
    val path = Path()
    val length = slot * count
    val steps = 60
    for (i in 0..steps) {
        val p = at(length * i / steps)
        if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
    }
    drawPath(path, Ink.Violet.copy(alpha = 0.10f), style = Stroke(9.dp.toPx(), cap = StrokeCap.Round))
    drawPath(path, Ink.Violet.copy(alpha = 0.22f), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
    drawPath(path, Color(0xFF8F8BE8).copy(alpha = 0.60f), style = Stroke(1.4.dp.toPx(), cap = StrokeCap.Round))
}

private fun DrawScope.drawTravel(at: (Float) -> Offset, from: Float, to: Float, t: Float) {
    val steps = 16
    for (i in 0 until steps) {
        val a = (t - i * 0.022f).coerceIn(0f, 1f)
        val b = (t - (i + 1) * 0.022f).coerceIn(0f, 1f)
        if (a <= b) continue
        val strength = 1 - i / steps.toFloat()
        drawLine(Ink.Gold.copy(alpha = 0.30f * strength), at(from + (to - from) * a), at(from + (to - from) * b), 8.dp.toPx() * strength, StrokeCap.Butt, blendMode = BlendMode.Plus)
        drawLine(Ink.PaleGold.copy(alpha = strength), at(from + (to - from) * a), at(from + (to - from) * b), 2.6.dp.toPx() * strength, StrokeCap.Butt)
    }
    val head = at(from + (to - from) * t)
    halo(head, 24.dp.toPx(), Ink.Gold)
    drawCircle(Color.White, 2.8.dp.toPx(), head)
}

private val shape = Path()

private fun DrawScope.drawNode(at: Offset, tab: Tab, lit: Float, signals: BarSignals, time: Float, burst: Float) {
    val hot = tab == Tab.Hearing && signals.recording
    val level = if (hot) signals.level() else 0f
    val color = if (hot) Ink.Coral else Ink.Gold
    val r = radius(tab).toPx() * (1 + 0.10f * lit + 0.22f * level)
    val strength = if (hot) 0.55f + 0.45f * level else lit
    halo(at, r * (2.1f + 0.7f * level), color.copy(alpha = 0.42f * strength.coerceAtLeast(0f)))
    shape.membrane(at, r, 0.030f + 0.035f * lit + 0.12f * level, time, tab.ordinal * 1.7f)
    drawPath(shape, Color(0xFF0A0B22))
    drawPath(shape, lerpColor(Color(0x33666AC8), color.copy(alpha = 0.26f), strength.coerceIn(0f, 1f)))
    drawPath(shape, lerpColor(Color(0xFF6C6FC4).copy(alpha = 0.65f), color, strength.coerceIn(0f, 1f)), style = Stroke((1.3f + 0.5f * lit).dp.toPx()))
    if (burst < 1f) {
        // The cell fires.
        for (k in 0..1) {
            val b = ((burst - k * 0.14f) / (1 - k * 0.14f)).coerceIn(0f, 1f)
            drawCircle(Ink.Gold.copy(alpha = (1 - b) * 0.55f), r * (1 + 1.5f * b), at, style = Stroke((2.4f * (1 - b) + 0.4f).dp.toPx()))
        }
    }
    if (tab == Tab.Dialogues && signals.processing != null) {
        val arc = r + 4.5.dp.toPx()
        drawArc(
            Ink.Teal, -90f, 360f * signals.processing.coerceIn(0.03f, 1f), false, at - Offset(arc, arc), Size(arc * 2, arc * 2), style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round),
        )
    }
    if (tab == Tab.Oracle && signals.thinking) {
        val b = (time * 5f) % 1f
        drawCircle(Ink.Gold.copy(alpha = (1 - b) * 0.6f), r * (1 + 0.7f * b), at, style = Stroke(1.6.dp.toPx()))
    }
}

@Composable
private fun Node(tab: Tab, selected: Boolean, lit: State<Float>, recording: Boolean, vertical: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val hot = tab == Tab.Hearing && recording
    Column(
        modifier.touchable(RoundedCornerShape(26.dp), role = Role.Tab, onClick = onClick).semantics { contentDescription = tab.meaning },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = if (vertical) Arrangement.Center else Arrangement.Top,
    ) {
        if (!vertical) Spacer(Modifier.height(CENTER - 25.dp))
        Box(Modifier.size(50.dp), contentAlignment = Alignment.Center) {
            Icon(
                tab.icon, null,
                Modifier.size(if (tab == Tab.Hearing) 25.dp else 21.dp).graphicsLayer {
                    val s = 1 + 0.10f * lit.value
                    scaleX = s
                    scaleY = s
                },
                tint = when {
                    hot -> Color.White
                    selected -> Ink.PaleGold
                    else -> Ink.Soft
                },
            )
        }
        Text(
            tab.label, Modifier.offset(y = 1.dp), color = if (hot) Ink.Coral else if (selected) Ink.PaleGold else Ink.Faint,
            fontFamily = InscriptionFont, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 1,
        )
    }
}

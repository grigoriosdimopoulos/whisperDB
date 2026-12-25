package com.whisperlm.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.theme.Ink

/** One line that leads somewhere or shows something. */
@Composable
fun SettingRow(icon: ImageVector, title: String, caption: String, modifier: Modifier = Modifier, color: Color = Ink.Gold, onClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().then(if (onClick != null) Modifier.touchable(RoundedCornerShape(20.dp), onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = color)
        Column(Modifier.weight(1f).padding(horizontal = 15.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Ink.Text)
            if (caption.isNotEmpty()) Text(caption, style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
        }
        if (trailing != null) trailing() else if (onClick != null) Icon(Glyphs.Next, null, Modifier.size(18.dp), tint = Ink.Faint)
    }
}

/** On or off: a synapse that a signal has crossed, or not. */
@Composable
fun SettingSwitch(icon: ImageVector, title: String, caption: String, on: Boolean, onChange: (Boolean) -> Unit) {
    SettingRow(icon, title, caption, Modifier.semantics { toggleableState = ToggleableState(on) }, onClick = { onChange(!on) }) { Synapse(on) }
}

@Composable
private fun Synapse(on: Boolean) {
    val t by animateFloatAsState(if (on) 1f else 0f, spring(0.62f, 380f), label = "switch")
    val path = remember { Path() }
    Canvas(Modifier.size(52.dp, 30.dp)) {
        val r = 9.5.dp.toPx()
        val left = Offset(r + 3.dp.toPx(), center.y)
        val right = Offset(size.width - r - 3.dp.toPx(), center.y)
        val color = lerpColor(Color(0xFF6C6FA8), Ink.Gold, t.coerceIn(0f, 1f))
        drawLine(color.copy(alpha = 0.25f), left, right, 9.dp.toPx(), StrokeCap.Round)
        drawLine(color.copy(alpha = 0.7f), left, right, 1.6.dp.toPx(), StrokeCap.Round)
        drawCircle(color.copy(alpha = 0.4f), 3.2.dp.toPx(), if (t > 0.5f) left else right)
        val at = Offset(left.x + (right.x - left.x) * t, center.y)
        // The cell stretches while it moves.
        val stretch = 1 + 0.35f * (4 * t * (1 - t)).coerceIn(0f, 1f)
        halo(at, r * 2.4f, Ink.Gold.copy(alpha = 0.55f * t.coerceIn(0f, 1f)))
        path.membrane(at, r * stretch, 0.05f, t.coerceIn(0f, 1f), 1.3f)
        drawPath(path, Color(0xFF0A0B22))
        drawPath(path, color.copy(alpha = 0.30f + 0.45f * t.coerceIn(0f, 1f)))
        drawPath(path, color, style = Stroke(1.6.dp.toPx()))
    }
}

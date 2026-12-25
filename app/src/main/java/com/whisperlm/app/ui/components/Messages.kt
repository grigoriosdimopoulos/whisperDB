package com.whisperlm.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.theme.Ink
import kotlinx.coroutines.delay

/** Short news for the person, shown for a moment on top of any screen. */
@Stable
class Messages {
    internal class Message(val text: String, val icon: ImageVector)

    internal var current: Message? by mutableStateOf(null)
        private set

    fun show(text: String, icon: ImageVector = Glyphs.Spark) {
        current = Message(text, icon)
    }

    internal fun clear(message: Message) {
        if (current === message) current = null
    }
}

val LocalMessages = staticCompositionLocalOf { Messages() }

@Composable
fun MessageHost(messages: Messages, modifier: Modifier = Modifier) {
    val message = messages.current
    var last by remember { mutableStateOf(message) }
    if (message != null) last = message
    LaunchedEffect(message) {
        if (message != null) {
            delay(2_200L + message.text.length * 28L)
            messages.clear(message)
        }
    }
    AnimatedVisibility(
        message != null, modifier,
        enter = slideInVertically(spring(0.7f, 300f)) { -it } + fadeIn() + scaleIn(initialScale = 0.8f),
        exit = slideOutVertically { -it / 2 } + fadeOut() + scaleOut(targetScale = 0.9f),
    ) {
        Glass(shape = CircleShape, color = Ink.PanelStrong, accent = Ink.Gold) {
            Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
                Icon(last?.icon ?: Glyphs.Spark, null, Modifier.size(18.dp), tint = Ink.Gold)
                Spacer(Modifier.width(10.dp))
                Text(last?.text.orEmpty(), color = Ink.Text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

package com.whisperlm.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.ripple
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import com.whisperlm.app.ui.brain.Brain
import com.whisperlm.app.ui.theme.Ink

/** A surface that gives way under the finger, springs back and lights up where it was touched. */
fun Modifier.touchable(
    shape: Shape,
    label: String? = null,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    glow: Color = Ink.Gold,
    onLongClick: (() -> Unit)? = null,
    longLabel: String? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) 0.96f else 1f, spring(dampingRatio = 0.5f, stiffness = 700f), label = "press")
    val haptics = LocalHaptics.current
    graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }.clip(shape).combinedClickable(
        interactionSource = source,
        indication = ripple(color = glow),
        enabled = enabled,
        onClickLabel = label,
        role = role,
        onLongClickLabel = longLabel,
        onLongClick = onLongClick?.let {
            {
                haptics.hold()
                it()
            }
        },
        onClick = {
            haptics.tick()
            onClick()
        },
    )
}

/** Wherever the finger comes down, the nearest nerve cell behind the glass fires. Nothing is taken away from what is on top. */
fun Modifier.touchesBrain(brain: Brain): Modifier = pointerInput(brain) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        brain.touch(down.position.x / size.width, down.position.y / size.height)
    }
}

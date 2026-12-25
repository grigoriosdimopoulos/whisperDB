package com.whisperlm.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.brain.LocalBrain
import com.whisperlm.app.ui.components.Epigraph
import com.whisperlm.app.ui.components.EpigraphView
import com.whisperlm.app.ui.components.Inscription
import com.whisperlm.app.ui.components.LocalHaptics
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * While the app opens, its name is written in the middle of the brain. Then the name
 * flies to its place on the first screen, and the screen appears around it.
 */
@Stable
class Curtain(open: Boolean) {
    /** The screens may begin to show themselves. */
    var open: Boolean by mutableStateOf(open)
        internal set

    /** The name has arrived; from now on the first screen draws it itself. */
    var lifted: Boolean by mutableStateOf(open)
        internal set

    /** Where the name has its place. */
    internal var place: Rect? by mutableStateOf(null)

    suspend fun awaitOpen() {
        if (!open) snapshotFlow { open }.first { it }
    }
}

val LocalCurtain = staticCompositionLocalOf { Curtain(true) }

/** Marks the inscription that takes over from the one of the opening. */
@Composable
fun Modifier.landingPlace(): Modifier {
    val curtain = LocalCurtain.current
    return onGloballyPositioned { if (!curtain.lifted) curtain.place = it.boundsInRoot() }.graphicsLayer { alpha = if (curtain.lifted) 1f else 0f }
}

internal val Glide = CubicBezierEasing(0.22f, 0.9f, 0.30f, 1f)

@Composable
internal fun Opening(curtain: Curtain, flight: Animatable<Float, *>) {
    val brain = LocalBrain.current
    val haptics = LocalHaptics.current
    var touched by remember { mutableStateOf(false) }
    var own by remember { mutableStateOf<Rect?>(null) }
    LaunchedEffect(Unit) {
        brain.arrive()
        // Whoever is in a hurry touches the screen.
        withTimeoutOrNull(1_900) { snapshotFlow { touched }.first { it } }
        curtain.open = true
        haptics.click()
        brain.spark(9)
        @Suppress("UNCHECKED_CAST")
        (flight as Animatable<Float, androidx.compose.animation.core.AnimationVector1D>).animateTo(1f, tween(820, easing = Glide))
        curtain.lifted = true
    }
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onPress = { touched = true }) }, contentAlignment = Alignment.Center) {
        Inscription(
            "ΜΝΗΜΗ", 48.dp,
            Modifier.offset(y = (-34).dp).onGloballyPositioned { own = it.boundsInRoot() }.graphicsLayer {
                val t = flight.value
                val from = own
                val to = curtain.place
                if (from == null || to == null || from.height <= 0f) {
                    // Nowhere to go: we fly through it.
                    alpha = (1 - 2 * t).coerceIn(0f, 1f)
                    scaleX = 1 + t
                    scaleY = scaleX
                } else {
                    val scale = 1 + (to.height / from.height - 1) * t
                    scaleX = scale
                    scaleY = scale
                    translationX = (to.center.x - from.center.x) * t
                    // A little arc instead of a straight line.
                    translationY = (to.center.y - from.center.y) * t * (0.55f + 0.45f * t)
                }
            },
            description = "Μνήμη", drawMillis = 1_250,
        )
        EpigraphView(
            Epigraph.Aeschylus, Modifier.offset(y = 62.dp).widthIn(max = 400.dp).padding(horizontal = 30.dp).graphicsLayer { alpha = (1 - 3 * flight.value).coerceIn(0f, 1f) },
            delayMillis = 450, withMeaning = false,
        )
    }
}

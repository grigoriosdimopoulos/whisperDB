package com.whisperlm.app.ui.navigation

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import com.whisperlm.app.ui.LocalFrame

val LocalShared = compositionLocalOf<SharedTransitionScope?> { null }
val LocalPlace = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** Something that exists on two screens and flies from one to the other. */
@Composable
fun Modifier.fliesAs(key: String): Modifier {
    val shared = LocalShared.current ?: return this
    val place = LocalPlace.current ?: return this
    // With both screens side by side there is nothing to fly.
    if (LocalFrame.current.wide) return this
    return with(shared) { this@fliesAs.sharedElement(rememberSharedContentState(key), place) }
}

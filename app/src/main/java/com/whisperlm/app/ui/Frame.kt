package com.whisperlm.app.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.components.fadingEdges
import com.whisperlm.app.ui.navigation.BarHeight

/** How the screens share the space with what is around them. */
@Immutable
class Frame(/** Unfolded phone or tablet: the way between the screens is at the side, and lists stand next to what is chosen in them. */ val wide: Boolean = false)

val LocalFrame = staticCompositionLocalOf { Frame() }

val ScreenEdge = 18.dp

/** Room for the system bars and, on the five main screens of a narrow phone, for our own bar. */
@Composable
fun screenPadding(withBar: Boolean, extraTop: Dp = 12.dp, extraBottom: Dp = 16.dp): PaddingValues {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bar = if (withBar && !LocalFrame.current.wide) BarHeight else 0.dp
    return PaddingValues(start = ScreenEdge, end = ScreenEdge, top = top + extraTop, bottom = bottom + bar + extraBottom)
}

/** The fitting end for what scrolls behind the clock and behind our own bar. */
@Composable
fun Modifier.fadingAtBars(withBar: Boolean): Modifier {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bar = if (withBar && !LocalFrame.current.wide) BarHeight else 0.dp
    return fadingEdges(top = top + 10.dp, topGone = top * 0.6f, bottom = bottom + bar + 12.dp, bottomGone = bottom * 0.6f + bar * 0.66f)
}

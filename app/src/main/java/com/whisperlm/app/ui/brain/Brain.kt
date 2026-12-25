package com.whisperlm.app.ui.brain

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * What the screens tell the brain behind them. Everything may be called from any
 * thread; the renderer picks it up with its next frame and moves there smoothly.
 */
@Stable
class Brain {
    /** Where we are; changing it starts a flight through the network. */
    @Volatile var region: Region = Region.Prefrontal

    /** How much is going on, 0 (rest) to 1 (thinking hard). */
    @Volatile var activity: Float = 0f

    /** Loudness of the voice that is being heard, 0 to 1. */
    @Volatile var voice: Float = 0f

    /** How dark the brain is, so that text in front of it can be read, 0 to 1. */
    @Volatile var dim: Float = 0f

    /** The graphics processor also works for the language model now: draw less often. */
    @Volatile var sharing: Boolean = false

    @Volatile internal var tiltX: Float = 0f
    @Volatile internal var tiltY: Float = 0f

    /** True when this device cannot draw the brain; the screens then show a still background. */
    var unavailable: Boolean by mutableStateOf(false)
        internal set

    internal sealed interface Event {
        class Touch(val x: Float, val y: Float) : Event
        class Spark(val count: Int) : Event
        data object Arrive : Event
    }

    internal val events = ConcurrentLinkedQueue<Event>()

    /** A finger at this place, 0 to 1 from the top left: the nearest cell fires. */
    fun touch(x: Float, y: Float) = post(Event.Touch(x, y))

    /** Some cells in view fire: a word was spoken, something was found. */
    fun spark(count: Int = 1) = post(Event.Spark(count))

    /** Begins far away and flies in. */
    fun arrive() = post(Event.Arrive)

    private fun post(event: Event) {
        // Nobody listens while the app is in the background.
        if (events.size < 64) events.add(event)
    }
}

val LocalBrain = staticCompositionLocalOf { Brain() }

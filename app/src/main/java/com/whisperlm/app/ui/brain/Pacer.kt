package com.whisperlm.app.ui.brain

import kotlin.math.max
import kotlin.math.min

/** How much trouble is taken for one picture of the brain. */
internal class Effort(
    /** It is a soft picture, so it does not need all pixels of the screen. */
    val pixels: Float,
    /** With the finest branches. */
    val fine: Boolean,
    /** Seconds until the next picture; 0 is as soon as wanted. */
    val pause: Float,
)

/**
 * Finds out what the phone can draw with ease. The background is the last thing that
 * may slow down the screens in front of it, so it gives way quickly, and it is slow
 * to ask for more again.
 */
internal class Pacer(calm: Boolean) {
    private val best = if (calm) 2 else 0
    private var at = best
    private var seconds = 0f
    private var pictures = 0
    private var goodFor = 0f
    private var patience = 20f
    private var climbed = false

    val effort: Effort get() = EFFORTS[at]

    /**
     * @param real seconds since the last picture
     * @param wanted seconds there should have been
     * @return true when the [effort] is another one from now on
     */
    fun measure(real: Float, wanted: Float): Boolean {
        if (real > 5f) { // nobody was looking
            forget()
            return false
        }
        seconds += real
        pictures++
        if (pictures < 45 && seconds < 1.5f) return false
        val passed = seconds
        val slowness = seconds / pictures / max(wanted, effort.pause)
        forget()
        if (slowness > 1.45f) {
            goodFor = 0f
            // More was too much: try again, but not so soon.
            if (climbed) patience = min(patience * 3, 900f)
            climbed = false
            if (at == EFFORTS.lastIndex) return false
            at = min(EFFORTS.lastIndex, at + if (slowness > 6) 3 else if (slowness > 2.5f) 2 else 1)
            return true
        }
        goodFor += passed
        if (at == best || goodFor < patience) return false
        goodFor = 0f
        climbed = true
        at--
        return true
    }

    /** What was measured so far does not count. */
    fun forget() {
        seconds = 0f
        pictures = 0
    }

    private companion object {
        val EFFORTS = listOf(
            Effort(1_050_000f, true, 0f), Effort(650_000f, true, 0f), Effort(400_000f, true, 0f), Effort(240_000f, true, 0f), Effort(130_000f, false, 0f),
            // Without a graphics processor at all: a still life that moves a little.
            Effort(130_000f, false, 0.1f), Effort(90_000f, false, 0.5f), Effort(60_000f, false, 2f),
        )
    }
}

package com.whisperlm.app.core

import android.os.Process

/**
 * Takes the time of a piece of work on this phone, for whoever compares two models. The stretches
 * between [pause] and [resume], in which somebody held the work up, are left out.
 *
 * A clock goes on while the phone lets an app stand still, as it does with one that is off screen and
 * has no service running; the processors then do nothing for it. A long stretch in which they did less
 * than half of what one of them can do was such a rest, and nobody can say how much of it was work:
 * the time is then 0, not measured. While a model works, several processors are busy at once.
 *
 * @param wall milliseconds on a clock that runs whenever the phone is awake
 * @param busy milliseconds that the processors have worked for this app, all of them added up
 */
class WorkClock(private val wall: () -> Long = { System.nanoTime() / 1_000_000 }, private val busy: () -> Long = Process::getElapsedCpuTime) {
    private var from = wall()
    private var busyFrom = busy()
    private var worked = 0L
    private var rested = false

    /** The work stops here, for a while or for good. */
    fun pause() {
        val stretch = wall() - from
        if (stretch >= LONG && (busy() - busyFrom) * 2 < stretch) rested = true
        worked += stretch
    }

    /** It goes on. */
    fun resume() {
        from = wall()
        busyFrom = busy()
    }

    /** Milliseconds of work up to the last [pause], at least 1; 0 when the app stood still in between. */
    val ms: Long get() = if (rested) 0 else worked.coerceAtLeast(1)

    private companion object {
        /** A shorter stretch hides no rest worth speaking of, and the time of the processors is told in coarse steps. */
        const val LONG = 20_000L
    }
}

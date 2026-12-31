package com.whisperlm.app.ml.speaker

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * What the network behind [Diarizer] is shown of the time before: the most telling moments of every voice, in the order
 * in which the voices came, and after them the latest moments as they were. That is how a voice keeps its number through
 * a recording of any length. The rules and their numbers belong to the network; it was trained with them.
 */
internal class VoiceMemory {
    private var kept = FloatArray(0)
    private var keptLikely = FloatArray(0)
    private var latest = FloatArray(0)
    private var chosen = false

    val traces: FloatArray get() = kept + latest

    /**
     * @param traces what the network made of the new moments
     * @param likely how likely each voice speaks in the moments of the memory and in the new ones
     * @param silence what the network makes of silence
     */
    fun add(traces: FloatArray, likely: FloatArray, silence: FloatArray) {
        val before = kept.size / WIDTH
        latest += traces
        val waiting = latest.size / WIDTH
        if (waiting <= LATEST) return
        val moving = min(waiting, max(PERIOD, waiting - LATEST))
        val all = kept + latest.copyOf(moving * WIDTH)
        // Moments that have been chosen before keep the likelihood they were chosen by.
        val allLikely = (if (chosen) keptLikely else likely.copyOf(before * VOICES)) + likely.copyOfRange(before * VOICES, (before + moving) * VOICES)
        latest = latest.copyOfRange(moving * WIDTH, latest.size)
        if (before + moving <= SIZE) {
            kept = all
            keptLikely = allLikely
        } else {
            choose(all, allLikely, silence)
            chosen = true
        }
    }

    private fun choose(all: FloatArray, likely: FloatArray, silence: FloatArray) {
        val moments = likely.size / VOICES
        val score = Array(VOICES) { FloatArray(moments) { Float.NEGATIVE_INFINITY } }
        for (i in 0 until moments) {
            // Moments in which a voice speaks alone say most about it.
            var others = 0f
            for (v in 0 until VOICES) others += logOf(1 - likely[i * VOICES + v])
            for (v in 0 until VOICES) {
                val p = likely[i * VOICES + v]
                if (p > 0.5f) score[v][i] = logOf(p) - logOf(1 - p) + others + LN2
            }
        }
        for (own in score) {
            if (own.count { it > 0 } >= LEAST) for (i in own.indices) if (own[i] <= 0) own[i] = Float.NEGATIVE_INFINITY
            for (i in SIZE until moments) own[i] += 0.05f
            // Every voice gets its share of the room, however little it says.
            for ((share, more) in listOf(STRONG to 2 * LN2, WEAK to LN2)) for (i in best(own.indices, share) { own[it] }) own[i] += more
        }
        val room = SIZE - VOICES
        val places = best((0 until VOICES * moments).filter { score[it / moments][it % moments] > Float.NEGATIVE_INFINITY }, room) { score[it / moments][it % moments] }.sorted()
        val order = ArrayList<Int>(SIZE)
        for (v in 0 until VOICES) {
            places.filterTo(order) { it / moments == v }
            order += SILENCE
        }
        while (order.size < SIZE) order += SILENCE

        kept = FloatArray(SIZE * WIDTH)
        keptLikely = FloatArray(SIZE * VOICES)
        for ((to, place) in order.withIndex()) {
            if (place == SILENCE) {
                silence.copyInto(kept, to * WIDTH)
            } else {
                val from = place % moments
                all.copyInto(kept, to * WIDTH, from * WIDTH, (from + 1) * WIDTH)
                likely.copyInto(keptLikely, to * VOICES, from * VOICES, (from + 1) * VOICES)
            }
        }
    }

    private fun best(among: Iterable<Int>, count: Int, by: (Int) -> Float) = among.sortedByDescending(by).take(count)

    private fun logOf(p: Float) = ln(max(p, 0.25f))

    companion object {
        /** How many voices the network can tell apart, and how many numbers it keeps of every moment. */
        const val VOICES = 8
        const val WIDTH = 512

        private const val LATEST = 40
        private const val PERIOD = 300
        private const val SIZE = 264
        private const val LEAST = 16
        private const val STRONG = 24
        private const val WEAK = 48
        private const val SILENCE = -1
        private const val LN2 = 0.6931472f
    }
}

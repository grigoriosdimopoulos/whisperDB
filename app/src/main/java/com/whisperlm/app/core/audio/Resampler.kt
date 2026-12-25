package com.whisperlm.app.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Converts a stream of samples to 16 kHz with a windowed-sinc filter. Dropping or
 * interpolating samples would fold high frequencies into the voice band, and
 * speech recognition is sensitive to exactly that.
 */
class Resampler(private val inputRate: Int, private val outputRate: Int = SAMPLE_RATE) {
    private val step = inputRate.toDouble() / outputRate
    private val cutoff = minOf(1.0, outputRate.toDouble() / inputRate) * 0.94
    private val half = ceil(ZERO_CROSSINGS / cutoff).toInt()
    private val table = FloatArray((half + 1) * PHASES + 2) { i ->
        val x = i.toDouble() / PHASES
        if (x >= half) 0f else (cutoff * sinc(cutoff * x) * (0.5 + 0.5 * cos(PI * x / half))).toFloat()
    }

    private var history = FloatArray(0)
    private var historyStart = 0L  // index of history[0] in the input stream
    private var produced = 0L
    private var received = 0L

    /** Feeds [count] samples and returns the output that is ready. */
    fun process(input: FloatArray, count: Int = input.size): FloatArray {
        if (inputRate == outputRate) {
            received += count
            return input.copyOf(count)
        }
        val joined = FloatArray(history.size + count)
        history.copyInto(joined)
        input.copyInto(joined, history.size, 0, count)
        history = joined
        received += count
        return drain(received - half)
    }

    /** The tail that was waiting for samples that will never come. */
    fun finish(): FloatArray = if (inputRate == outputRate) FloatArray(0) else drain(received)

    private fun drain(limit: Long): FloatArray {
        var n = 0
        while ((produced + n) * step < limit) n++
        val out = FloatArray(n)
        for (k in 0 until n) {
            val center = (produced + k) * step
            val from = maxOf(historyStart, ceil(center - half).toLong())
            val to = minOf(historyStart + history.size - 1, floor(center + half).toLong())
            var sum = 0f
            var i = from
            while (i <= to) {
                val x = abs(center - i) * PHASES
                val index = x.toInt()
                val frac = (x - index).toFloat()
                sum += history[(i - historyStart).toInt()] * (table[index] + (table[index + 1] - table[index]) * frac)
                i++
            }
            out[k] = sum
        }
        produced += n
        val keepFrom = floor(produced * step - half).toLong().coerceIn(historyStart, historyStart + history.size)
        history = history.copyOfRange((keepFrom - historyStart).toInt(), history.size)
        historyStart = keepFrom
        return out
    }

    private fun sinc(x: Double) = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)

    private companion object {
        const val ZERO_CROSSINGS = 16
        const val PHASES = 256
    }
}

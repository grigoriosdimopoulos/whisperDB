package com.whisperlm.app.ml.speaker

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Log-mel features the way the network behind [Diarizer] knows them: 128 bands on Slaney's scale, 25 ms windows every 10 ms. */
internal class MelBands {
    private val fourier = Fourier(FFT)
    private val window = FloatArray(WINDOW) { (0.5 - 0.5 * cos(2 * PI * it / (WINDOW - 1))).toFloat() }

    /** The first bin that each band listens to, and how much it takes from there on. */
    private val lowest = IntArray(BANDS)
    private val weights: Array<FloatArray>

    init {
        val edges = DoubleArray(BANDS + 2) { hertz(mel(NYQUIST) * it / (BANDS + 1)) }
        weights = Array(BANDS) { band ->
            val (low, center, high) = edges.slice(band..band + 2)
            val all = FloatArray(FFT / 2 + 1) { bin ->
                val here = bin * NYQUIST / (FFT / 2)
                (max(0.0, min((here - low) / (center - low), (high - here) / (high - center))) * 2 / (high - low)).toFloat()
            }
            lowest[band] = all.indexOfFirst { it > 0 }.coerceAtLeast(0)
            all.copyOfRange(lowest[band], max(lowest[band], all.indexOfLast { it > 0 } + 1))
        }
    }

    /**
     * The rows of [frames] moments, one after the other.
     *
     * @param sound starts [BEFORE] samples ahead of the first moment and holds [needed] samples
     */
    fun compute(sound: FloatArray, frames: Int): FloatArray {
        val out = FloatArray(frames * BANDS)
        val re = FloatArray(FFT)
        val im = FloatArray(FFT)
        val power = FloatArray(FFT / 2 + 1)
        for (f in 0 until frames) {
            re.fill(0f)
            im.fill(0f)
            for (i in 0 until WINDOW) {
                val at = f * SHIFT + i + 1
                re[i] = (sound[at] - 0.97f * sound[at - 1]) * window[i]
            }
            fourier.transform(re, im)
            for (i in power.indices) power[i] = re[i] * re[i] + im[i] * im[i]
            for (band in 0 until BANDS) {
                val own = weights[band]
                val from = lowest[band]
                var sum = 0f
                for (i in own.indices) sum += own[i] * power[from + i]
                out[f * BANDS + band] = ln(sum + FLOOR)
            }
        }
        return out
    }

    private fun mel(hertz: Double) = if (hertz < 1000) hertz * 3 / 200 else 15 + ln(hertz / 1000) * 27 / ln(6.4)

    private fun hertz(mel: Double) = if (mel < 15) mel * 200 / 3 else 1000 * exp((mel - 15) * ln(6.4) / 27)

    companion object {
        const val BANDS = 128
        const val SHIFT = 160

        /** Half a window, and one sample more for the difference to the one before. */
        const val BEFORE = 201

        fun needed(frames: Int) = (frames - 1) * SHIFT + WINDOW + 1

        private const val WINDOW = 400
        private const val FFT = 512
        private const val NYQUIST = 8_000.0
        private const val FLOOR = 5.9604645e-8f
    }
}

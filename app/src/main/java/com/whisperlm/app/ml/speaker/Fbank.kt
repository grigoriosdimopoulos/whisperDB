package com.whisperlm.app.ml.speaker

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin

/**
 * Log-mel features exactly as Kaldi computes them (80 bands, 25 ms windows every
 * 10 ms), because that is what the voice print model was trained on.
 */
class Fbank {
    private val window = FloatArray(WINDOW) { (0.54 - 0.46 * cos(2 * PI * it / (WINDOW - 1))).toFloat() }
    private val cosTable = FloatArray(FFT / 2) { cos(2 * PI * it / FFT).toFloat() }
    private val sinTable = FloatArray(FFT / 2) { sin(2 * PI * it / FFT).toFloat() }
    private val reversed = IntArray(FFT) { Integer.reverse(it) ushr (32 - LOG2_FFT) }

    // Each FFT bin belongs to at most two neighbouring triangles: the falling side of one, the rising side of the next.
    private val bandOf = IntArray(FFT / 2)
    private val rising = FloatArray(FFT / 2)

    init {
        val low = mel(20.0)
        val step = (mel(8000.0) - low) / (BANDS + 1)
        for (i in 0 until FFT / 2) {
            val position = (mel(16000.0 * i / FFT) - low) / step
            bandOf[i] = if (position <= 0) -1 else position.toInt()
            rising[i] = (position - position.toInt()).toFloat()
        }
    }

    /** Returns one row of [BANDS] values per frame. */
    fun compute(samples: FloatArray): Array<FloatArray> {
        val frames = if (samples.size < WINDOW) 0 else 1 + (samples.size - WINDOW) / SHIFT
        val re = FloatArray(FFT)
        val im = FloatArray(FFT)
        val frame = FloatArray(WINDOW)
        val bands = FloatArray(BANDS + 2)
        return Array(frames) { f ->
            val start = f * SHIFT
            var mean = 0f
            for (i in 0 until WINDOW) mean += samples[start + i]
            mean /= WINDOW
            for (i in 0 until WINDOW) frame[i] = (samples[start + i] - mean) * 32768f
            for (i in WINDOW - 1 downTo 1) frame[i] -= 0.97f * frame[i - 1]
            frame[0] -= 0.97f * frame[0]

            re.fill(0f)
            im.fill(0f)
            for (i in 0 until WINDOW) re[reversed[i]] = frame[i] * window[i]
            fft(re, im)

            bands.fill(0f)
            for (i in 1 until FFT / 2) {
                val band = bandOf[i]
                if (band < 0) continue
                val power = re[i] * re[i] + im[i] * im[i]
                // Triangle b rises between points b and b + 1 and falls between b + 1 and b + 2.
                if (band < BANDS) bands[band] += power * rising[i]
                if (band in 1..BANDS) bands[band - 1] += power * (1f - rising[i])
            }
            FloatArray(BANDS) { ln(max(bands[it], EPSILON)) }
        }
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        var size = 2
        while (size <= FFT) {
            val half = size / 2
            val stride = FFT / size
            var start = 0
            while (start < FFT) {
                var k = 0
                for (i in start until start + half) {
                    val j = i + half
                    val wr = cosTable[k]
                    val wi = -sinTable[k]
                    val tr = re[j] * wr - im[j] * wi
                    val ti = re[j] * wi + im[j] * wr
                    re[j] = re[i] - tr
                    im[j] = im[i] - ti
                    re[i] += tr
                    im[i] += ti
                    k += stride
                }
                start += size
            }
            size *= 2
        }
    }

    private fun mel(hz: Double) = 1127.0 * ln(1.0 + hz / 700.0)

    companion object {
        const val BANDS = 80
        const val WINDOW = 400
        const val SHIFT = 160
        private const val FFT = 512
        private const val LOG2_FFT = 9
        private const val EPSILON = 1.1920929e-7f
    }
}

package com.whisperlm.app.ml.speaker

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max

/** Pulls apart two voices that speak at the same time. */
interface VoiceSplit {
    /** Two sounds that together are about the one of [Separator.LENGTH] samples. Which is whose nobody knows. */
    fun split(sound: FloatArray): List<FloatArray>
}

/** The network TIGER, which works on four seconds of sound as a picture of its frequencies over time. It is read when it is asked for the first time. */
class Separator(model: Lazy<File>, threads: Int) : VoiceSplit, Closeable {
    private val environment = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
    private val options = sparing(threads)
    private val loading = lazy { environment.createSession(model.value.path, options) }
    private val session by loading
    private val picture = Picture()

    override fun split(sound: FloatArray): List<FloatArray> {
        val input = FloatBuffer.wrap(picture.of(sound))
        OnnxTensor.createTensor(environment, input, longArrayOf(1, 2, Picture.BINS.toLong(), Picture.FRAMES.toLong())).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val out = (result[0] as OnnxTensor).floatBuffer
                return picture.back(FloatArray(out.remaining()).also { out.get(it) })
            }
        }
    }

    override fun close() {
        if (loading.isInitialized()) session.close()
        options.close()
    }

    companion object {
        const val LENGTH = 64_000

        /** What it needs while it is at work. */
        const val MEMORY = 1_100L shl 20
    }
}

/** The frequencies of [Separator.LENGTH] samples over time, and the way back from there to sounds. */
internal class Picture {
    private val fourier = Fourier(WINDOW)
    private val window = FloatArray(WINDOW) { (0.5 - 0.5 * cos(2 * PI * it / WINDOW)).toFloat() }

    /** How often each sample is counted when the windows are laid over each other. */
    private val weight = FloatArray(Separator.LENGTH + WINDOW).also { for (f in 0 until FRAMES) for (i in 0 until WINDOW) it[f * SHIFT + i] += window[i] * window[i] }

    /** All real parts, bin after bin, and then all imaginary ones. */
    fun of(sound: FloatArray): FloatArray {
        val out = FloatArray(2 * BINS * FRAMES)
        val re = FloatArray(WINDOW)
        val im = FloatArray(WINDOW)
        for (f in 0 until FRAMES) {
            for (i in 0 until WINDOW) {
                // At both ends the sound is mirrored.
                var at = f * SHIFT + i - WINDOW / 2
                if (at < 0) at = -at
                if (at >= sound.size) at = 2 * (sound.size - 1) - at
                re[i] = sound[at] * window[i]
            }
            im.fill(0f)
            fourier.transform(re, im)
            for (bin in 0 until BINS) {
                out[bin * FRAMES + f] = re[bin]
                out[(BINS + bin) * FRAMES + f] = im[bin]
            }
        }
        return out
    }

    /** The two sounds whose pictures lie one behind the other in [pictures]. */
    fun back(pictures: FloatArray): List<FloatArray> {
        val sums = List(2) { FloatArray(Separator.LENGTH + WINDOW) }
        val re = FloatArray(WINDOW)
        val im = FloatArray(WINDOW)
        val size = 2 * BINS * FRAMES
        for (f in 0 until FRAMES) {
            // Both at once, the second one as the imaginary part. The transform is turned around by taking the conjugate before and after.
            for (bin in 0 until WINDOW) {
                val mirrored = bin >= BINS
                val at = (if (mirrored) WINDOW - bin else bin) * FRAMES + f
                val sign = if (mirrored) -1 else 1
                // The sound is real: at its two ends the picture has no imaginary part.
                val edge = if (bin == 0 || bin == BINS - 1) 0 else 1
                val firstIm = sign * edge * pictures[at + BINS * FRAMES]
                val secondIm = sign * edge * pictures[size + at + BINS * FRAMES]
                re[bin] = pictures[at] - secondIm
                im[bin] = -(firstIm + pictures[size + at])
            }
            fourier.transform(re, im)
            for (i in 0 until WINDOW) {
                sums[0][f * SHIFT + i] += re[i] / WINDOW * window[i]
                sums[1][f * SHIFT + i] -= im[i] / WINDOW * window[i]
            }
        }
        return sums.map { sum -> FloatArray(Separator.LENGTH) { sum[it + WINDOW / 2] / max(weight[it + WINDOW / 2], 1e-8f) } }
    }

    companion object {
        const val WINDOW = 640
        const val SHIFT = 160
        const val BINS = WINDOW / 2 + 1
        const val FRAMES = Separator.LENGTH / SHIFT + 1
    }
}

package com.whisperlm.app.ml.speaker

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.sqrt

/** How somebody sounds: a unit vector, similar for recordings of the same person. */
class VoicePrint(val vector: FloatArray, val speechMs: Long)

/** What the [Diarizer] asks about ten seconds of sound. */
interface VoiceSense {
    /** For each frame of a window, a bit for each of the three local voices that is active. */
    fun activity(window: FloatArray): ByteArray

    /** Voice print of the frames of [Fbank] output that belong to one person. */
    fun embed(frames: List<FloatArray>): FloatArray
}

/**
 * The two small neural networks behind «who is speaking»:
 * pyannote segmentation 3.0 finds when up to three voices are active in ten
 * seconds of sound, CAM++ turns speech into a voice print.
 */
class SpeakerModels(segmentation: File, embedding: File, threads: Int) : VoiceSense, Closeable {
    private val environment = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setInterOpNumThreads(1)
    }
    private val segmenter = environment.createSession(segmentation.path, options)
    private val embedder = environment.createSession(embedding.path, options)

    override fun activity(window: FloatArray): ByteArray {
        require(window.size == WINDOW)
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(window), longArrayOf(1, 1, WINDOW.toLong())).use { input ->
            segmenter.run(mapOf(segmenter.inputNames.first() to input)).use { result ->
                val scores = (result[0] as OnnxTensor).floatBuffer
                return ByteArray(FRAMES) { f ->
                    var best = 0
                    for (c in 1 until CLASSES.size) if (scores.get(f * CLASSES.size + c) > scores.get(f * CLASSES.size + best)) best = c
                    CLASSES[best]
                }
            }
        }
    }

    override fun embed(frames: List<FloatArray>): FloatArray {
        val mean = FloatArray(Fbank.BANDS)
        for (frame in frames) for (b in mean.indices) mean[b] += frame[b]
        for (b in mean.indices) mean[b] /= frames.size
        val buffer = FloatBuffer.allocate(frames.size * Fbank.BANDS)
        for (frame in frames) for (b in mean.indices) buffer.put(frame[b] - mean[b])
        buffer.rewind()
        OnnxTensor.createTensor(environment, buffer, longArrayOf(1, frames.size.toLong(), Fbank.BANDS.toLong())).use { input ->
            embedder.run(mapOf(embedder.inputNames.first() to input)).use { result ->
                val out = (result[0] as OnnxTensor).floatBuffer
                return FloatArray(out.remaining()) { out.get(it) }.normalized()
            }
        }
    }

    override fun close() {
        segmenter.close()
        embedder.close()
        options.close()
    }

    companion object {
        const val WINDOW = 160_000
        const val FRAMES = 589

        /** Samples from one frame to the next, and to the centre of the first. */
        const val FRAME_SHIFT = 270
        const val FRAME_CENTER = 495

        /** What the network answers: nobody, one of three voices, or two at once. */
        private val CLASSES = byteArrayOf(0, 1, 2, 4, 3, 5, 6)
    }
}

internal fun FloatArray.normalized(): FloatArray {
    var sum = 0.0
    for (v in this) sum += v * v
    val scale = if (sum > 0) (1 / sqrt(sum)).toFloat() else 0f
    return FloatArray(size) { this[it] * scale }
}

internal fun dot(a: FloatArray, b: FloatArray): Float {
    // Four sums side by side keep the processor busy; this is the innermost loop of the grouping.
    var s0 = 0f
    var s1 = 0f
    var s2 = 0f
    var s3 = 0f
    var i = 0
    while (i + 3 < a.size) {
        s0 += a[i] * b[i]
        s1 += a[i + 1] * b[i + 1]
        s2 += a[i + 2] * b[i + 2]
        s3 += a[i + 3] * b[i + 3]
        i += 4
    }
    while (i < a.size) {
        s0 += a[i] * b[i]
        i++
    }
    return s0 + s1 + s2 + s3
}

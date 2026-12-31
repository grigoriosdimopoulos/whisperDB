package com.whisperlm.app.ml.speaker

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.exp
import kotlin.math.sqrt

/** How somebody sounds: a unit vector, similar for recordings of the same person. */
class VoicePrint(val vector: FloatArray, val speechMs: Long)

/** What the network makes of a piece of sound, together with what it was shown of the time before. */
class Impression(
    /** How likely each of the [VoiceMemory.VOICES] voices speaks, for every hundredth of a second: first of the memory, then of the piece. */
    val likely: FloatArray,
    /** What is worth remembering of every moment of the piece, [VoiceMemory.WIDTH] numbers for each. */
    val traces: FloatArray,
    /** and of silence. */
    val silence: FloatArray,
)

/** What the [Diarizer] asks about the sound. */
interface VoiceSense {
    /** @param bands rows of [MelBands], and [memory] the traces of moments before them */
    fun listen(bands: FloatArray, memory: FloatArray): Impression

    /** Voice print of the frames of [Fbank] output that belong to one person. */
    fun embed(frames: List<FloatArray>): FloatArray
}

/**
 * The two neural networks behind «who is speaking»: Nemotron 3 Diarization follows up to eight voices through a
 * recording, also where they speak at the same time, and CAM++ turns speech into a voice print. Each of them is read
 * when it is asked for the first time.
 */
class SpeakerModels(voices: File, embedding: File, threads: Int) : VoiceSense, Closeable {
    private val environment = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
    private val options = sparing(threads)
    private val first = lazy { environment.createSession(voices.path, options) }
    private val second = lazy { environment.createSession(embedding.path, options) }
    private val listener by first
    private val embedder by second

    override fun listen(bands: FloatArray, memory: FloatArray): Impression {
        val frames = bands.size / MelBands.BANDS
        val remembered = memory.size / VoiceMemory.WIDTH
        val moments = remembered + (frames + FRAMES - 1) / FRAMES
        tensor(bands, 1, frames, MelBands.BANDS).use { sound ->
            tensor(memory, 1, remembered, VoiceMemory.WIDTH).use { before ->
                OnnxTensor.createTensor(environment, LongBuffer.wrap(LongArray(moments) { 1 }), longArrayOf(1, moments.toLong())).use { all ->
                    listener.run(mapOf("input_features" to sound, "cached_embeds" to before, "attention_mask" to all)).use { result ->
                        val likely = floats(result, "logits")
                        check(likely.size == moments * FRAMES * VoiceMemory.VOICES) { "${likely.size} numbers for $moments moments" }
                        for (i in likely.indices) likely[i] = 1 / (1 + exp(-likely[i]))
                        return Impression(likely, floats(result, "chunk_embeds"), floats(result, "silence_embeds"))
                    }
                }
            }
        }
    }

    override fun embed(frames: List<FloatArray>): FloatArray {
        val mean = FloatArray(Fbank.BANDS)
        for (frame in frames) for (b in mean.indices) mean[b] += frame[b]
        for (b in mean.indices) mean[b] /= frames.size
        val rows = FloatArray(frames.size * Fbank.BANDS) { frames[it / Fbank.BANDS][it % Fbank.BANDS] - mean[it % Fbank.BANDS] }
        tensor(rows, 1, frames.size, Fbank.BANDS).use { input ->
            embedder.run(mapOf(embedder.inputNames.first() to input)).use { result ->
                return floats(result, embedder.outputNames.first()).normalized()
            }
        }
    }

    private fun tensor(values: FloatArray, vararg shape: Int): OnnxTensor {
        val lengths = LongArray(shape.size) { shape[it].toLong() }
        // There is no memory yet at the start of a recording.
        if (values.isEmpty()) return OnnxTensor.createTensor(environment, ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder()), lengths, OnnxJavaType.FLOAT)
        return OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), lengths)
    }

    private fun floats(result: OrtSession.Result, name: String): FloatArray {
        val out = (result.get(name).get() as OnnxTensor).floatBuffer
        return FloatArray(out.remaining()).also { out.get(it) }
    }

    override fun close() {
        for (session in listOf(first, second)) if (session.isInitialized()) session.value.close()
        options.close()
    }

    companion object {
        /** Hundredths of a second in one moment of the network's memory. */
        const val FRAMES = 8
    }
}

/**
 * For a network that gives back what memory it needed after every piece of sound. Left to itself it keeps all of that and
 * takes twice as much to begin with, two gigabytes for the [Separator], and is no faster for it.
 */
internal fun sparing(threads: Int) = OrtSession.SessionOptions().apply {
    setIntraOpNumThreads(threads)
    setInterOpNumThreads(1)
    setCPUArenaAllocator(false)
    setMemoryPatternOptimization(false)
}

internal fun FloatArray.normalized(): FloatArray {
    var sum = 0.0
    for (v in this) sum += v * v
    val scale = if (sum > 0) (1 / sqrt(sum)).toFloat() else 0f
    return FloatArray(size) { this[it] * scale }
}

internal fun dot(a: FloatArray, b: FloatArray): Float {
    var sum = 0f
    for (i in a.indices) sum += a[i] * b[i]
    return sum
}

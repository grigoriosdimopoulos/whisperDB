package com.whisperlm.app.core.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Records straight to disk from its own thread, so that neither the length of the
 * conversation nor a busy screen matters. One instance per recording.
 */
class Recorder(private val file: File) {
    private val _level = MutableStateFlow(0f)
    private val _elapsedMs = MutableStateFlow(0L)

    /** Loudness right now, 0 (silence) to 1 (very loud). */
    val level: StateFlow<Float> = _level
    val elapsedMs: StateFlow<Long> = _elapsedMs

    @Volatile private var running = false
    @Volatile var paused = false
    @Volatile var failure: Throwable? = null
        private set

    private val waveform = WaveformBuilder()
    private var worker: Thread? = null

    @SuppressLint("MissingPermission") // the caller asks for it before starting
    fun start() {
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) throw IOException("this microphone cannot record 16 kHz")
        val record = AudioRecord(
            // Tuned for speech recognition: no echo canceller or noise gate that eats distant voices.
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minimum, SAMPLE_RATE * 2),
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IOException("the microphone is in use")
        }
        val writer = WavWriter(file)
        running = true
        worker = thread(name = "recorder", priority = Thread.MAX_PRIORITY) {
            val buffer = ShortArray(SAMPLE_RATE / 25) // 40 ms
            var smooth = 0f
            try {
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException("the microphone is in use")
                while (running) {
                    val n = record.read(buffer, 0, buffer.size)
                    if (n < 0) throw IOException("microphone error $n")
                    if (paused) {
                        smooth *= 0.8f
                        _level.value = smooth
                        continue
                    }
                    writer.write(buffer, n)
                    waveform.add(buffer, n)
                    val now = loudness(buffer, n)
                    smooth = if (now > smooth) now * 0.7f + smooth * 0.3f else now * 0.25f + smooth * 0.75f
                    _level.value = smooth
                    _elapsedMs.value = writer.samples * 1000 / SAMPLE_RATE
                }
            } catch (e: Exception) {
                failure = e
            } finally {
                running = false
                _level.value = 0f
                runCatching { record.stop() }
                record.release()
                runCatching { writer.close() }
            }
        }
    }

    val isRunning: Boolean get() = running

    /** Stops, waits until the file is complete and returns its waveform. */
    fun stop(): ByteArray {
        running = false
        worker?.join(3_000)
        return waveform.build()
    }

    private fun loudness(pcm: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sum = 0.0
        for (i in 0 until count) {
            val v = pcm[i] / 32768.0
            sum += v * v
        }
        val db = 20 * log10(sqrt(sum / count) + 1e-6)
        // A quiet room is about -55 dB, a voice close to the phone about -15 dB.
        return ((db + 55) / 42).toFloat().coerceIn(0f, 1f)
    }
}

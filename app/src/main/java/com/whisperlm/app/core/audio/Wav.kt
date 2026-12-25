package com.whisperlm.app.core.audio

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/** All recordings are kept as 16 kHz mono 16-bit WAV: what the models read, and playable everywhere. */
const val SAMPLE_RATE = 16_000
private const val HEADER = 44

/**
 * Writes a WAV file while it is being recorded. The header is brought up to date
 * every few seconds, so a recording survives even if the phone switches off.
 */
class WavWriter(file: File) : Closeable {
    private val out = RandomAccessFile(file, "rw").apply { setLength(0) }
    private var bytes = 0L
    private var bytesAtLastHeader = 0L
    private var buffer = ByteArray(0)

    val samples: Long get() = bytes / 2

    init {
        writeHeader()
    }

    fun write(pcm: ShortArray, count: Int = pcm.size) {
        if (buffer.size < count * 2) buffer = ByteArray(count * 2)
        for (i in 0 until count) {
            val v = pcm[i].toInt()
            buffer[2 * i] = v.toByte()
            buffer[2 * i + 1] = (v shr 8).toByte()
        }
        out.write(buffer, 0, count * 2)
        bytes += count * 2
        if (bytes - bytesAtLastHeader > SAMPLE_RATE * 2 * 5) writeHeader()
    }

    private fun writeHeader() {
        out.seek(0)
        out.write(wavHeader(bytes))
        out.seek(HEADER + bytes)
        bytesAtLastHeader = bytes
    }

    override fun close() {
        writeHeader()
        out.close()
    }
}

private fun wavHeader(dataBytes: Long): ByteArray =
    ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt((dataBytes + HEADER - 8).toInt()).put("WAVE".toByteArray())
        put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
        put("data".toByteArray()).putInt(dataBytes.toInt())
    }.array()

/** Random access to a recording made by [WavWriter]. */
class WavFile(file: File) : Closeable {
    private val input = RandomAccessFile(file, "r")
    private val dataOffset: Long
    val samples: Long

    init {
        val head = ByteArray(12)
        input.readFully(head)
        require(String(head, 0, 4) == "RIFF" && String(head, 8, 4) == "WAVE") { "not a WAV file" }
        var offset = -1L
        var size = 0L
        val chunk = ByteArray(8)
        while (offset < 0) {
            input.readFully(chunk)
            val id = String(chunk, 0, 4)
            val length = ByteBuffer.wrap(chunk, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            if (id == "data") {
                offset = input.filePointer
                val available = input.length() - offset
                size = if (length == 0L || length > available) available else length
            } else {
                input.seek(input.filePointer + length + (length and 1))
            }
        }
        dataOffset = offset
        samples = size / 2
    }

    val durationMs: Long get() = samples * 1000 / SAMPLE_RATE

    /** Reads [count] samples from [first]; whatever lies outside the recording is silence. */
    fun read(first: Long, count: Int): FloatArray {
        val out = FloatArray(count)
        val from = first.coerceIn(0, samples)
        val to = (first + count).coerceIn(0, samples)
        val n = (to - from).toInt()
        if (n <= 0) return out
        val raw = ByteArray(n * 2)
        input.seek(dataOffset + from * 2)
        input.readFully(raw)
        val shift = (from - first).toInt()
        for (i in 0 until n) {
            out[i + shift] = ((raw[2 * i].toInt() and 0xFF) or (raw[2 * i + 1].toInt() shl 8)) / 32768f
        }
        return out
    }

    override fun close() = input.close()
}

/**
 * Collects the loudness of a recording of unknown length into a fixed number of
 * slices: whenever the slices run out, neighbours are merged and each one covers
 * twice the time.
 */
class WaveformBuilder(private val slices: Int = 160) {
    private val peaks = FloatArray(slices * 2)
    private var used = 0
    private var perSlice = SAMPLE_RATE / 20
    private var inSlice = 0
    private var peak = 0f

    fun add(pcm: ShortArray, count: Int = pcm.size) {
        for (i in 0 until count) {
            peak = maxOf(peak, abs(pcm[i].toInt()) / 32768f)
            if (++inSlice >= perSlice) flush()
        }
    }

    private fun flush() {
        if (used == peaks.size) {
            for (i in 0 until used / 2) peaks[i] = maxOf(peaks[2 * i], peaks[2 * i + 1])
            used /= 2
            perSlice *= 2
            // The slice being closed now covers only half of the new length.
            peaks[used] = peak
            return
        }
        peaks[used++] = peak
        peak = 0f
        inSlice = 0
    }

    /** One byte per slice, louder parts higher, scaled to the loudest moment. */
    fun build(): ByteArray {
        if (inSlice > perSlice / 4 && used < peaks.size) {
            peaks[used++] = peak
            inSlice = 0
            peak = 0f
        }
        if (used == 0) return ByteArray(0)
        val max = maxOf(peaks.take(used).max(), 0.02f)
        return ByteArray(used) { i ->
            // Ears hear loudness logarithmically; a square root is close enough to look right.
            (kotlin.math.sqrt(peaks[i] / max) * 127f).roundToInt().coerceIn(0, 127).toByte()
        }
    }
}

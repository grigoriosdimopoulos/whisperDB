package com.whisperlm.app

import com.whisperlm.app.core.audio.Resampler
import com.whisperlm.app.core.audio.SAMPLE_RATE
import com.whisperlm.app.core.audio.Stillness
import com.whisperlm.app.core.audio.WavFile
import com.whisperlm.app.core.audio.WavWriter
import com.whisperlm.app.core.audio.WaveformBuilder
import com.whisperlm.app.core.audio.parseMediaDate
import com.whisperlm.app.core.audio.toMono
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioTest {
    @get:Rule val folder = TemporaryFolder()

    private fun sine(hz: Double, rate: Int, count: Int) = FloatArray(count) { (0.5 * sin(2 * PI * hz * it / rate)).toFloat() }
    private fun rms(x: FloatArray, from: Int, to: Int): Double {
        var sum = 0.0
        for (i in from until to) sum += x[i] * x[i]
        return sqrt(sum / (to - from))
    }

    private fun resample(input: FloatArray, rate: Int, chunk: Int): FloatArray {
        val r = Resampler(rate)
        val out = ArrayList<Float>()
        for (start in input.indices step chunk) out += r.process(input.copyOfRange(start, minOf(input.size, start + chunk))).asList()
        out += r.finish().asList()
        return out.toFloatArray()
    }

    @Test fun wavSurvivesARoundTrip() {
        val file = File(folder.root, "a.wav")
        val pcm = ShortArray(40_000) { (it * 7 % 60_000 - 30_000).toShort() }
        WavWriter(file).use { w -> pcm.asList().chunked(777).forEach { w.write(it.toShortArray()) } }
        WavFile(file).use { wav ->
            assertEquals(40_000, wav.samples)
            assertEquals(2_500, wav.durationMs)
            val part = wav.read(1_000, 500)
            for (i in part.indices) assertEquals(pcm[1_000 + i] / 32768f, part[i], 1e-6f)
            // Outside of the recording there is silence.
            val edge = wav.read(39_990, 20)
            assertEquals(pcm[39_999] / 32768f, edge[9], 1e-6f)
            assertEquals(0f, edge[10], 0f)
            assertEquals(0f, wav.read(-5, 5).sum(), 0f)
        }
    }

    /** During a phone call Android gives every other app zeros instead of sound. */
    @Test fun aMicrophoneThatIsCutOffIsNotAQuietRoom() {
        val slice = SAMPLE_RATE / 25
        val nothing = ShortArray(slice)
        // Even at night a microphone hears itself.
        val night = ShortArray(slice) { if (it % 50 == 0) 1 else 0 }
        val stillness = Stillness()
        repeat(500) { assertFalse(stillness.add(night)) }

        val reactions = List(100) { stillness.add(nothing) }
        assertEquals("noticed after three seconds", 3 * 25, reactions.indexOf(true) + 1)
        assertTrue(reactions.takeLast(25).all { it })
        assertFalse("hears again at once", stillness.add(night))

        repeat(70) { stillness.add(nothing) }
        stillness.end()
        repeat(70) { assertFalse(stillness.add(nothing)) }
        // Only what has arrived counts, not the whole buffer.
        assertFalse(Stillness(enough = 10).add(nothing, 9))
        assertTrue(Stillness(enough = 10).add(nothing, 10))
    }

    @Test fun aRecordingThatWasCutOffCanStillBeRead() {
        val file = File(folder.root, "b.wav")
        val writer = WavWriter(file)
        repeat(12) { writer.write(ShortArray(SAMPLE_RATE) { 100 }) }
        // Never closed: the header is a few seconds old.
        WavFile(file).use { assertTrue("${it.samples}", it.samples >= SAMPLE_RATE * 5) }
        writer.close()
        WavFile(file).use { assertEquals(12L * SAMPLE_RATE, it.samples) }
    }

    @Test fun resamplingKeepsTheVoiceBandAndDropsWhatWouldAlias() {
        for (rate in listOf(44_100, 48_000, 8_000, 22_050, 96_000)) {
            val out = resample(sine(1_000.0, rate, rate), rate, 1_000)
            assertEquals("length at $rate", 16_000.0, out.size.toDouble(), 2.0)
            val expected = sine(1_000.0, 16_000, out.size)
            for (i in 500 until 15_500) assertEquals("rate $rate sample $i", expected[i], out[i], 0.004f)
        }
        // 11 kHz cannot exist at 16 kHz; it must vanish instead of turning into 5 kHz.
        val alias = resample(sine(11_000.0, 48_000, 48_000), 48_000, 4_096)
        val db = 20 * log10(rms(alias, 500, 15_500) / 0.3535)
        assertTrue("alias at $db dB", db < -60)
    }

    @Test fun chunkSizeDoesNotChangeTheResult() {
        val input = sine(440.0, 44_100, 44_100)
        val a = resample(input, 44_100, 1_152)
        val b = resample(input, 44_100, 44_100)
        assertEquals(b.size, a.size)
        for (i in a.indices) assertEquals(b[i], a[i], 1e-5f)
    }

    @Test fun everySampleFormatBecomesMono() {
        fun buffer(bytes: Int, fill: ByteBuffer.() -> Unit) = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN).apply(fill).apply { rewind() }
        val pcm16 = buffer(8) { putShort(16_384).putShort(0).putShort(-16_384).putShort(-16_384) }
        assertArrayEquals(floatArrayOf(0.25f, -0.5f), toMono(pcm16, 2, 2), 1e-6f)
        assertArrayEquals(floatArrayOf(0.5f, -1f), toMono(buffer(8) { putFloat(0.5f).putFloat(-1f) }, 1, 4), 1e-6f)
        assertArrayEquals(floatArrayOf(0.5f, -0.5f), toMono(buffer(6) { put(0).put(0).put(0x40).put(0).put(0).put(0xC0.toByte()) }, 1, 21), 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0.5f), toMono(buffer(2) { put(128.toByte()).put(192.toByte()) }, 1, 3), 1e-6f)
    }

    @Test fun waveformHasAUsefulSizeForAnyLength() {
        for (seconds in listOf(1, 10, 100, 1_000)) {
            val builder = WaveformBuilder()
            repeat(seconds) { s -> builder.add(ShortArray(SAMPLE_RATE) { (if (s % 2 == 0) 20_000 else 200).toShort() }) }
            val wave = builder.build()
            assertTrue("$seconds s: ${wave.size}", wave.size in 15..320)
            assertEquals(127, wave.max().toInt())
        }
        assertEquals(0, WaveformBuilder().build().size)
    }

    @Test fun datesInMediaFiles() {
        assertEquals(1_778_596_200_000, parseMediaDate("20260512T143000.000Z"))
        assertEquals(null, parseMediaDate("nonsense"))
        assertTrue(abs(parseMediaDate("2026-05-12T14:30:00")!! - 1_778_596_200_000) < 1)
    }
}

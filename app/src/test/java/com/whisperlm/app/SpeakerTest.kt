package com.whisperlm.app

import com.whisperlm.app.core.audio.SAMPLE_RATE
import com.whisperlm.app.core.audio.WavFile
import com.whisperlm.app.core.audio.WavWriter
import com.whisperlm.app.ml.speaker.Clustering
import com.whisperlm.app.ml.speaker.Diarization
import com.whisperlm.app.ml.speaker.Diarizer
import com.whisperlm.app.ml.speaker.Fbank
import com.whisperlm.app.ml.speaker.SpeakerModels
import com.whisperlm.app.ml.speaker.Turn
import com.whisperlm.app.ml.speaker.VoiceMatcher
import com.whisperlm.app.ml.speaker.VoiceSense
import com.whisperlm.app.ml.speaker.normalized
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.Word
import com.whisperlm.app.processing.Aligner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class SpeakerTest {

    @Test fun featuresAreTheSameAsKaldis() {
        val expected = javaClass.getResourceAsStream("/fbank_reference.f32")!!.readBytes()
            .let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer() }
        var seed = 12345L
        val samples = FloatArray(16_000) { n ->
            seed = (seed * 1_103_515_245 + 12_345) and 0x7fffffff
            val noise = seed / 0x7fffffff.toDouble() - 0.5
            (0.3 * sin(2 * PI * 220 * n / 16_000) + 0.2 * sin(2 * PI * 1234.5 * n / 16_000) * (n / 8_000.0) + 0.02 * noise).toFloat()
        }
        val features = Fbank().compute(samples)
        assertEquals(98, features.size)
        var worst = 0f
        for (f in features.indices) for (b in 0 until 80) worst = maxOf(worst, abs(features[f][b] - expected.get(f * 80 + b)))
        assertTrue("largest difference $worst", worst < 0.02f)
    }

    @Test fun groupsVectorsThatPointTheSameWay() {
        val random = Random(7)
        val people = List(4) { FloatArray(64) { random.nextFloat() - 0.5f }.normalized() }
        val owners = List(120) { random.nextInt(4) }
        val voices = owners.map { who -> FloatArray(64) { people[who][it] + (random.nextFloat() - 0.5f) * 0.12f }.normalized() }
        val groups = Clustering.group(voices, 0.5f)
        assertEquals(4, groups.toSet().size)
        for (i in voices.indices) for (j in 0 until i) assertEquals(owners[i] == owners[j], groups[i] == groups[j])
        assertEquals(1, Clustering.group(voices.take(1), 0.5f).size)
    }

    @Test fun voicesOfOneWindowGoToDifferentGroups() {
        val both = listOf(floatArrayOf(0.8f, 0.7f, 0f), floatArrayOf(0.9f, 0.2f, 0f))
        assertEquals(listOf(1, 0), Clustering.assign(both).toList())
        assertEquals(listOf(0, 0), Clustering.assign(listOf(floatArrayOf(0.8f), floatArrayOf(0.9f))).toList())
        val three = Clustering.assign(listOf(floatArrayOf(0.9f, 0.1f), floatArrayOf(0.8f, 0.2f), floatArrayOf(0.1f, 0.7f)))
        assertEquals(listOf(0, 0, 1), three.toList())
    }

    /** Tells voices apart by their pitch, so that sounds can stand in for people. */
    private class Pitch : VoiceSense {
        override fun activity(window: FloatArray): ByteArray {
            val seen = ArrayList<Int>()
            return ByteArray(SpeakerModels.FRAMES) { f ->
                val center = SpeakerModels.FRAME_CENTER + f * SpeakerModels.FRAME_SHIFT
                val near = window.copyOfRange((center - 200).coerceAtLeast(0), (center + 200).coerceAtMost(window.size))
                if (near.maxOf { abs(it) } < 0.05f) return@ByteArray 0
                val pitch = (1 until near.size).count { near[it] >= 0 != near[it - 1] >= 0 } / 8
                if (pitch !in seen) seen += pitch
                (1 shl minOf(seen.indexOf(pitch), 2)).toByte()
            }
        }

        override fun embed(frames: List<FloatArray>): FloatArray {
            val loudest = (0 until Fbank.BANDS).maxBy { band -> frames.sumOf { it[band].toDouble() } }
            return FloatArray(512) { if (it == loudest) 1f else 0f }
        }
    }

    /** @param parts pitch in hertz (0 for silence) and seconds */
    private fun whoSpeaks(vararg parts: Pair<Int, Double>): Diarization {
        val file = File.createTempFile("voices", ".wav")
        try {
            WavWriter(file).use { writer ->
                for ((hertz, seconds) in parts) {
                    writer.write(ShortArray((seconds * SAMPLE_RATE).toInt()) { (9_000 * sin(2 * PI * hertz * it / SAMPLE_RATE)).toInt().toShort() })
                }
            }
            return WavFile(file).use { runBlocking { Diarizer(Pitch()).diarize(it) } }
        } finally {
            file.delete()
        }
    }

    @Test fun twoPeopleAreFoundInRecordingsOfAnyLength() {
        for (seconds in listOf(2.0, 3.0, 4.5, 5.5, 7.0, 10.0, 25.0, 60.0)) {
            val found = whoSpeaks(300 to seconds, 0 to 0.5, 1_500 to seconds)
            val length = (seconds * 1_000).toLong()
            assertEquals("$seconds s each", listOf(0, 1), found.turns.map { it.speaker })
            assertEquals(2, found.voices.size)
            val (first, second) = found.turns
            for ((time, expected) in listOf(first.startMs to 0L, first.endMs to length, second.startMs to length + 500, second.endMs to 2 * length + 500)) {
                assertTrue("$seconds s each: ${found.turns}", abs(time - expected) < 120)
            }
        }
    }

    @Test fun onePersonStaysOnePerson() {
        for (seconds in listOf(1.0, 6.0, 12.0, 40.0)) assertEquals(1, whoSpeaks(300 to seconds).voices.size)
        // A short noise in between is nobody.
        assertEquals(1, whoSpeaks(300 to 6.0, 0 to 0.3, 1_500 to 0.6, 0 to 0.3, 300 to 1.5).voices.size)
        assertEquals(1, whoSpeaks(300 to 30.0, 0 to 0.3, 1_500 to 0.6, 0 to 0.3, 300 to 30.0).voices.size)
        assertTrue(whoSpeaks(0 to 8.0).voices.isEmpty())
    }

    @Test fun recognisesPeopleOnlyWhenSure() {
        val a = floatArrayOf(1f, 0f, 0f)
        val b = floatArrayOf(0f, 1f, 0f)
        val known = mapOf(1L to listOf(a), 2L to listOf(b))
        val (sure, unsure, stranger) = VoiceMatcher.match(
            listOf(floatArrayOf(0.9f, 0.1f, 0.42f).normalized(), floatArrayOf(0.5f, 0.1f, 0.86f).normalized(), floatArrayOf(0f, 0f, 1f)), known,
        )
        assertTrue(sure!!.certain && sure.personId == 1L)
        assertTrue(!unsure!!.certain && unsure.personId == 1L)
        assertNull(stranger)
    }

    private fun words(vararg items: Triple<Long, Long, String>) = items.map { Word(it.first, it.second, it.third) }

    @Test fun sentencesAreSplitWhereTheVoiceChanges() {
        val words = words(
            Triple(0, 400, " Πότε"), Triple(400, 800, " έρχεσαι;"), Triple(1_000, 1_300, " Αύριο"), Triple(1_300, 1_600, " στις"), Triple(1_600, 2_000, " έξι."),
        )
        val lines = Aligner.align(listOf(TranscriptSegment(0, 2_000, words)), listOf(Turn(0, 0, 850), Turn(1, 950, 2_100)))
        assertEquals(listOf(0 to "Πότε έρχεσαι;", 1 to "Αύριο στις έξι."), lines.map { it.speaker to it.text })
        assertEquals(1_000L, lines[1].startMs)
    }

    @Test fun oneWordInTheMiddleDoesNotTearASentenceApart() {
        val words = words(Triple(0, 400, " Θα"), Triple(400, 800, " πάμε"), Triple(800, 1_200, " όλοι"), Triple(1_200, 1_600, " μαζί"), Triple(1_600, 2_000, " αύριο."))
        val turns = listOf(Turn(0, 0, 800), Turn(1, 750, 1_150), Turn(0, 1_150, 2_000))
        assertEquals(1, Aligner.align(listOf(TranscriptSegment(0, 2_000, words)), turns).size)
    }

    @Test fun textWithoutVoicesStillBecomesLines() {
        val segment = TranscriptSegment(0, 900, words(Triple(0, 400, " Γεια"), Triple(400, 900, " σου.")))
        assertEquals("Γεια σου.", Aligner.align(listOf(segment), emptyList()).single().text)
        assertTrue(Aligner.align(emptyList(), emptyList()).isEmpty())
    }

    /**
     * Measures against recordings with known speakers. Runs only when MNEME_EVAL
     * names a folder with pairs of NAME.wav and NAME.json (turns: [start, end, speaker]).
     */
    @Test fun diarizationErrorOnReferenceRecordings() {
        val folder = System.getenv("MNEME_EVAL")?.let(::File)
        assumeTrue(folder != null && folder.isDirectory)
        val assets = File("src/main/assets/models")
        val clips = folder!!.listFiles { f -> f.extension == "wav" }!!.sorted()
            .filter { System.getenv("MNEME_EVAL_ONLY")?.toRegex()?.containsMatchIn(it.name) ?: true }
        SpeakerModels(File(assets, "speaker-segmentation.onnx"), File(assets, "speaker-embedding.onnx"), 2).use { models ->
            val diarizer = Diarizer(models)
            var wrong = 0.0
            var total = 0.0
            for (clip in clips) {
                val started = System.nanoTime()
                val result = WavFile(clip).use { runBlocking { diarizer.diarize(it) } }
                val (error, speech, people) = compare(result.turns, File(clip.path.removeSuffix(".wav") + ".json").readText())
                wrong += error
                total += speech
                println("%s error %.1f%% voices %d of %d in %.1f s".format(clip.name, 100 * error / speech, result.voices.size, people, (System.nanoTime() - started) / 1e9))
            }
            println("overall error %.1f%%".format(100 * wrong / total))
            assertTrue(wrong / total < 0.3)
        }
    }

    /** Diarization error in seconds, seconds of speech, number of speakers in the reference. */
    private fun compare(turns: List<Turn>, json: String): Triple<Double, Double, Int> {
        val reference = Regex("\\[([0-9.e-]+), ([0-9.e-]+), \"([^\"]+)\"]").findAll(json).map { m ->
            Triple(m.groupValues[1].toDouble(), m.groupValues[2].toDouble(), m.groupValues[3])
        }.toList()
        val names = reference.map { it.third }.distinct()
        val found = turns.maxOfOrNull { it.speaker + 1 } ?: 0
        val frames = (maxOf(reference.maxOf { it.second }, (turns.maxOfOrNull { it.endMs } ?: 0) / 1000.0) * 100).toInt() + 1
        val truth = Array(names.size) { BooleanArray(frames) }
        for ((a, b, s) in reference) for (f in (a * 100).toInt()..(b * 100).toInt().coerceAtMost(frames - 1)) truth[names.indexOf(s)][f] = true
        val guess = Array(found) { BooleanArray(frames) }
        for (t in turns) for (f in (t.startMs / 10).toInt()..(t.endMs / 10).toInt().coerceAtMost(frames - 1)) guess[t.speaker][f] = true
        // Best pairing of names, greedily by overlap: close enough to the optimum for a report.
        val pairs = truth.indices.flatMap { a -> guess.indices.map { b -> Triple(a, b, (0 until frames).count { truth[a][it] && guess[b][it] }) } }.sortedByDescending { it.third }
        val partner = IntArray(names.size) { -1 }
        for ((a, b, _) in pairs) if (partner[a] < 0 && b !in partner) partner[a] = b
        var error = 0
        var speech = 0
        for (f in 0 until frames) {
            val real = truth.count { it[f] }
            val said = guess.count { it[f] }
            val right = truth.indices.count { truth[it][f] && partner[it] >= 0 && guess[partner[it]][f] }
            error += maxOf(real, said) - right
            speech += real
        }
        return Triple(error / 100.0, speech / 100.0, names.size)
    }
}

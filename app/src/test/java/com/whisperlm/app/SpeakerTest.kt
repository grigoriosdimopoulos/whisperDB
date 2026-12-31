package com.whisperlm.app

import com.whisperlm.app.core.audio.SAMPLE_RATE
import com.whisperlm.app.core.audio.WavFile
import com.whisperlm.app.core.audio.WavWriter
import com.whisperlm.app.ml.speaker.Diarization
import com.whisperlm.app.ml.speaker.Diarizer
import com.whisperlm.app.ml.speaker.Fbank
import com.whisperlm.app.ml.speaker.Fourier
import com.whisperlm.app.ml.speaker.Impression
import com.whisperlm.app.ml.speaker.MelBands
import com.whisperlm.app.ml.speaker.Picture
import com.whisperlm.app.ml.speaker.Separator
import com.whisperlm.app.ml.speaker.SpeakerModels
import com.whisperlm.app.ml.speaker.TrackMaker
import com.whisperlm.app.ml.speaker.Tracks
import com.whisperlm.app.ml.speaker.Turn
import com.whisperlm.app.ml.speaker.VoiceMatcher
import com.whisperlm.app.ml.speaker.VoiceMemory
import com.whisperlm.app.ml.speaker.VoiceSense
import com.whisperlm.app.ml.speaker.VoiceSplit
import com.whisperlm.app.ml.speaker.normalized
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.Word
import com.whisperlm.app.processing.Aligner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class SpeakerTest {

    /** The same sounds that the numbers in the resources were made from. */
    private fun sounds(): FloatArray {
        var seed = 12345L
        return FloatArray(16_000) { n ->
            seed = (seed * 1_103_515_245 + 12_345) and 0x7fffffff
            val noise = seed / 0x7fffffff.toDouble() - 0.5
            (0.3 * sin(2 * PI * 220 * n / 16_000) + 0.2 * sin(2 * PI * 1234.5 * n / 16_000) * (n / 8_000.0) + 0.02 * noise).toFloat()
        }
    }

    private fun numbers(name: String) = javaClass.getResourceAsStream("/$name")!!.readBytes().let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer() }

    @Test fun featuresAreTheSameAsKaldis() {
        val expected = numbers("fbank_reference.f32")
        val features = Fbank().compute(sounds())
        assertEquals(98, features.size)
        var worst = 0f
        for (f in features.indices) for (b in 0 until 80) worst = maxOf(worst, abs(features[f][b] - expected.get(f * 80 + b)))
        assertTrue("largest difference $worst", worst < 0.02f)
    }

    @Test fun bandsAreThoseTheNetworkWasTrainedWith() {
        val expected = numbers("mel_reference.f32")
        val padded = FloatArray(MelBands.needed(100))
        sounds().let { it.copyInto(padded, MelBands.BEFORE, 0, minOf(it.size, padded.size - MelBands.BEFORE)) }
        val bands = MelBands().compute(padded, 100)
        assertEquals(expected.remaining(), bands.size)
        // Behind the last sample there is nothing in the reference, and here half a click.
        val worst = (0 until 98 * MelBands.BANDS).maxOf { abs(bands[it] - expected.get(it)) }
        assertTrue("largest difference $worst", worst < 0.02f)
    }

    @Test fun transformsLengthsThatAreNoPowerOfTwo() {
        val random = Random(3)
        for (size in listOf(8, 512, 640, 96)) {
            val re = FloatArray(size) { random.nextFloat() - 0.5f }
            val im = FloatArray(size) { random.nextFloat() - 0.5f }
            val (a, b) = re.copyOf() to im.copyOf()
            Fourier(size).transform(a, b)
            for (k in 0 until size step 7) {
                var sumRe = 0.0
                var sumIm = 0.0
                for (n in 0 until size) {
                    val turn = -2 * PI * k * n / size
                    sumRe += re[n] * cos(turn) - im[n] * sin(turn)
                    sumIm += re[n] * sin(turn) + im[n] * cos(turn)
                }
                assertEquals("$size: $k", sumRe, a[k].toDouble(), 1e-3)
                assertEquals("$size: $k", sumIm, b[k].toDouble(), 1e-3)
            }
        }
    }

    @Test fun aSoundComesBackFromItsPicture() {
        val random = Random(5)
        val one = FloatArray(Separator.LENGTH) { (0.2 * sin(it * 0.1) + 0.1 * random.nextDouble()).toFloat() }
        val other = FloatArray(Separator.LENGTH) { (0.3 * sin(it * 0.37)).toFloat() }
        val picture = Picture()
        val back = picture.back(picture.of(one) + picture.of(other))
        for (i in one.indices) {
            assertEquals(one[i], back[0][i], 1e-4f)
            assertEquals(other[i], back[1][i], 1e-4f)
        }
    }

    /** The expected sums come from the rules as NVIDIA wrote them down, run on the same numbers. */
    @Test fun memoryKeepsTheMostTellingMoments() {
        var seed = 99L
        val random = {
            seed = (seed * 1_103_515_245 + 12_345) and 0x7fffffff
            seed / 0x7fffffff.toDouble()
        }
        val memory = VoiceMemory()
        val silence = FloatArray(VoiceMemory.WIDTH).also { it[0] = -1f }
        val sums = List(5) { step ->
            // Every moment is known by its number. Five voices take turns of 25 moments.
            val new = FloatArray(340 * VoiceMemory.WIDTH).also { for (i in 0 until 340) it[i * VoiceMemory.WIDTH] = step * 340f + i }
            val all = memory.traces + new
            val likely = FloatArray(all.size / VoiceMemory.WIDTH * VoiceMemory.VOICES) { at ->
                val moment = all[at / VoiceMemory.VOICES * VoiceMemory.WIDTH].toInt()
                val q = random()
                (if (moment >= 0 && moment / 25 % 5 == at % VoiceMemory.VOICES) 0.6 + 0.4 * q else 0.55 * q * q).toFloat()
            }
            memory.add(new, likely, silence)
            assertEquals(304 * VoiceMemory.WIDTH, memory.traces.size)
            (0 until 304).sumOf { memory.traces[it * VoiceMemory.WIDTH].toInt() }
        }
        assertEquals(listOf(52_139, 109_295, 167_763, 228_759, 288_707), sums)
    }

    /** Tells voices apart by their pitch, so that sounds can stand in for people. Two at once are heard as two. */
    private class Pitch(private vararg val pitches: Int = intArrayOf(300, 1_500)) : VoiceSense {
        private val seen = ArrayList<Int>()

        override fun listen(bands: FloatArray, memory: FloatArray): Impression {
            val remembered = memory.size / VoiceMemory.WIDTH
            val rows = bands.size / MelBands.BANDS
            val moments = (rows + SpeakerModels.FRAMES - 1) / SpeakerModels.FRAMES
            val likely = FloatArray((remembered + moments) * SpeakerModels.FRAMES * VoiceMemory.VOICES) { 0.01f }
            for (row in 0 until rows) for (pitch in pitches) {
                val loud = (band(pitch) - 1..band(pitch) + 1).maxOf { bands[row * MelBands.BANDS + it] } > -4
                if (!loud) continue
                if (pitch !in seen) seen += pitch
                likely[(remembered * SpeakerModels.FRAMES + row) * VoiceMemory.VOICES + seen.indexOf(pitch)] = 0.99f
            }
            return Impression(likely, FloatArray(moments * VoiceMemory.WIDTH), FloatArray(VoiceMemory.WIDTH))
        }

        private fun band(hertz: Int) = (if (hertz < 1_000) hertz * 0.015 else 15 + 27 * ln(hertz / 1_000.0) / ln(6.4)).let { (it / 45.245 * 129).toInt() - 1 }

        override fun embed(frames: List<FloatArray>): FloatArray {
            val loudest = (0 until Fbank.BANDS).maxBy { band -> frames.sumOf { it[band].toDouble() } }
            return FloatArray(512) { if (it == loudest) 1f else 0f }
        }
    }

    /** Hears the same as [Pitch], but from the row [since] on it is no surer of anything than [sure]. */
    private class Doubtful(private val since: Int, private val sure: Float, private val pitch: VoiceSense = Pitch()) : VoiceSense by pitch {
        override fun listen(bands: FloatArray, memory: FloatArray) = pitch.listen(bands, memory).also {
            for (i in since * VoiceMemory.VOICES until it.likely.size) it.likely[i] = min(it.likely[i], sure)
        }
    }

    /** @param parts pitches in hertz, all at once, and seconds */
    private fun <T> recording(vararg parts: Pair<List<Int>, Double>, use: (WavFile) -> T): T {
        val file = File.createTempFile("voices", ".wav")
        try {
            WavWriter(file).use { writer ->
                for ((pitches, seconds) in parts) {
                    writer.write(ShortArray((seconds * SAMPLE_RATE).toInt()) { i -> pitches.sumOf { 9_000 * sin(2 * PI * it * i / SAMPLE_RATE) }.toInt().toShort() })
                }
            }
            return WavFile(file).use(use)
        } finally {
            file.delete()
        }
    }

    /** @param parts pitch in hertz (0 for silence) and seconds */
    private fun whoSpeaks(vararg parts: Pair<Int, Double>): Diarization =
        recording(*parts.map { (hertz, seconds) -> listOfNotNull(hertz.takeIf { it > 0 }) to seconds }.toTypedArray()) { runBlocking { Diarizer(Pitch()).diarize(it) } }

    @Test fun twoPeopleAreFoundInRecordingsOfAnyLength() {
        for (seconds in listOf(2.0, 3.0, 4.5, 5.5, 7.0, 10.0, 25.0, 60.0)) {
            val found = whoSpeaks(300 to seconds, 0 to 0.5, 1_500 to seconds)
            val length = (seconds * 1_000).toLong()
            assertEquals("$seconds s each", listOf(0, 1), found.turns.map { it.speaker })
            assertEquals(2, found.voices.size)
            val (first, second) = found.turns
            for ((time, expected) in listOf(first.startMs to 0L, first.endMs to length, second.startMs to length + 500, second.endMs to 2 * length + 500)) {
                assertTrue("$seconds s each: ${found.turns}", abs(time - expected) < 40)
            }
        }
    }

    @Test fun onePersonStaysOnePerson() {
        for (seconds in listOf(1.0, 6.0, 12.0, 40.0)) assertEquals(1, whoSpeaks(300 to seconds).voices.size)
        // A click in between is nobody, and a breath is no end.
        assertEquals(1, whoSpeaks(300 to 6.0, 0 to 0.2, 1_500 to 0.08, 0 to 0.2, 300 to 1.5).voices.size)
        assertEquals(1, whoSpeaks(300 to 30.0, 0 to 0.2, 300 to 30.0).turns.size)
        assertTrue(whoSpeaks(0 to 8.0).voices.isEmpty())
        assertTrue(whoSpeaks().voices.isEmpty())
    }

    @Test fun whoSpeaksAtTheSameTimeIsHeardAtTheSameTime() {
        val found = recording(listOf(1_500) to 3.0, listOf(1_500, 300) to 1.0, listOf(300) to 2.0) { runBlocking { Diarizer(Pitch()).diarize(it) } }
        assertEquals(listOf(0, 1), found.turns.map { it.speaker })
        assertTrue("${found.turns}", abs(found.turns[0].endMs - 4_000) < 40 && abs(found.turns[1].startMs - 3_000) < 40)
        // Each is known by how they sound alone.
        val (high, low) = found.voices.map { voice -> voice.vector.indices.maxBy { voice.vector[it] } }
        assertTrue("$high over $low", high > low)
    }

    /** Parts what is above 900 hertz from what is below, and hands them out in the wrong order every other time. */
    private class Sieve : VoiceSplit {
        private val picture = Picture()
        var asked = 0

        override fun split(sound: FloatArray): List<FloatArray> {
            val all = picture.of(sound)
            val only = { bins: IntRange -> FloatArray(all.size) { if (it / Picture.FRAMES % Picture.BINS in bins) all[it] else 0f } }
            val both = picture.back(only(0..35) + only(36 until Picture.BINS))
            return if (asked++ % 2 == 0) both else both.reversed()
        }
    }

    /** How much of a pitch there is in a part of a sound. */
    private fun FloatArray.strength(hertz: Int): Double {
        val a = indices.sumOf { this[it] * cos(2 * PI * hertz * it / SAMPLE_RATE) }
        val b = indices.sumOf { this[it] * sin(2 * PI * hertz * it / SAMPLE_RATE) }
        return kotlin.math.sqrt(a * a + b * b) / size
    }

    @Test fun everybodyIsHeardByThemselves() {
        val file = File.createTempFile("tracks", ".wav")
        try {
            val sieve = Sieve()
            recording(listOf(300) to 5.0, listOf(300, 1_500) to 1.0, listOf(1_500) to 5.0, listOf(300, 1_500) to 2.0, listOf<Int>() to 1.0, listOf(300) to 45.0) { audio ->
                runBlocking {
                    val sense = Pitch()
                    val tracks = TrackMaker(sieve, sense).make(audio, Diarizer(sense).diarize(audio), file)
                    assertEquals(2, sieve.asked)
                    WavFile(file).use { heard ->
                        assertEquals(heard.samples, tracks.pieces.last().end)
                        for (piece in tracks.pieces) {
                            assertTrue(piece.end - piece.begin <= 30 * SAMPLE_RATE)
                            val (own, foreign) = if (piece.voice == 0) 300 to 1_500 else 1_500 to 300
                            for (part in piece.parts) {
                                // Without the edges, where a little of what is around is kept.
                                val sound = heard.read(part.at + 4_000, part.length - 8_000)
                                assertTrue("${piece.voice} at ${part.from}", sound.strength(own) > 3 * sound.strength(foreign))
                            }
                        }
                    }
                    // Nothing was forgotten: every voice speaks as long as it did.
                    for ((voice, seconds) in listOf(0 to 53.0, 1 to 8.0)) {
                        assertEquals(seconds, tracks.pieces.filter { it.voice == voice }.sumOf { piece -> piece.parts.sumOf { it.length } } / 16_000.0, 1.2)
                    }
                    // And it is known when that was: the high one began again after eleven seconds.
                    val second = tracks.pieces.first { it.voice == 1 }.parts.first()
                    assertEquals(5_000.0, second.from / 16.0, 200.0)
                    val place = tracks.place(second.at / 16 + 300, second.at / 16 + 500)
                    assertEquals(Turn(1, second.from / 16 + 300, second.from / 16 + 500), place)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test fun withoutASplitterEverybodyIsStillCutOut() {
        val file = File.createTempFile("tracks", ".wav")
        try {
            recording(listOf(300) to 5.0, listOf(300, 1_500) to 1.0, listOf(1_500) to 5.0) { audio ->
                runBlocking {
                    val sense = Pitch()
                    val told = ArrayList<Float>()
                    val tracks = TrackMaker(null, sense).make(audio, Diarizer(sense).diarize(audio), file) { told += it }
                    assertEquals(listOf(0, 1), tracks.pieces.map { it.voice })
                    assertTrue(told.isEmpty())
                    WavFile(file).use { heard ->
                        // Where both speak both are heard, and only there.
                        val part = tracks.pieces[0].parts.single()
                        val alone = heard.read(part.at + 16_000, 48_000)
                        val together = heard.read(part.at + 84_000, 8_000)
                        assertTrue(alone.strength(300) > 20 * alone.strength(1_500))
                        assertEquals(1.0, together.strength(1_500) / together.strength(300), 0.1)
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test fun whoeverIsHeardFaintlyKeepsTheirWords() {
        fun turns(since: Int, sure: Float) = recording(listOf(300) to 5.0, listOf(1_500) to 4.0, listOf(300) to 3.0, listOf(1_500) to 4.0) {
            runBlocking { Diarizer(Doubtful(since, sure)).diarize(it).turns }
        }
        val clear = turns(0, 1f)
        assertEquals(listOf(0, 1, 0, 1), clear.map { it.speaker })
        // For the last seven seconds the network knows who it is, but would not swear to it.
        val faint = turns(900, 0.4f)
        assertEquals(listOf(0, 1, 0, 1), faint.map { it.speaker })
        for ((one, other) in clear.zip(faint)) {
            assertEquals(one.startMs.toDouble(), other.startMs.toDouble(), 150.0)
            assertEquals(one.endMs.toDouble(), other.endMs.toDouble(), 150.0)
        }
        // Hardly anything is nobody, and so is who has never been heard clearly.
        assertEquals(listOf(0, 1), turns(900, 0.1f).map { it.speaker })
        assertTrue(turns(0, 0.4f).isEmpty())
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

    @Test fun whatIsSaidAtTheSameTimeStandsInTwoLines() {
        // The first one speaks for six seconds, the second one twice during that. In the tracks they lie one behind the other.
        val tracks = Tracks(
            listOf(
                Tracks.Piece(0, 0, 112_000, listOf(Tracks.Part(3_200, 16_000, 96_000))),
                Tracks.Piece(1, 112_000, 160_000, listOf(Tracks.Part(115_200, 32_000, 8_000), Tracks.Part(131_200, 104_000, 16_000))),
            ),
        )
        val first = words(Triple(200, 900, " Λοιπόν"), Triple(1_000, 1_900, " άκου."), Triple(2_000, 3_500, " Αύριο"), Triple(3_500, 6_000, " φεύγουμε"))
        val second = words(Triple(7_250, 7_600, " Ναι."), Triple(8_300, 9_100, " Τι ώρα;"))
        val lines = Aligner.align(listOf(TranscriptSegment(200, 6_000, first), TranscriptSegment(7_250, 9_100, second)), tracks)
        assertEquals(listOf(0 to "Λοιπόν άκου.", 1 to "Ναι.", 0 to "Αύριο φεύγουμε", 1 to "Τι ώρα;"), lines.map { it.speaker to it.text })
        assertEquals(listOf(1_000L, 2_050L, 2_800L, 6_600L), lines.map { it.startMs })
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
        SpeakerModels(File(assets, "speaker-diarization.onnx"), File(assets, "speaker-embedding.onnx"), 2).use { models ->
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

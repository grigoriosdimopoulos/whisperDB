package com.whisperlm.app.ml.speaker

import com.whisperlm.app.core.audio.SAMPLE_RATE
import com.whisperlm.app.core.audio.WavFile
import com.whisperlm.app.core.audio.WavWriter
import java.io.File
import java.util.Random
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.ensureActive

/**
 * A recording taken apart by voice: a sound file in which every piece holds what one person says, and nothing of the
 * others. The hearing model is given that instead of the recording. It then need not follow two people at once, and
 * whose words they are is known from the piece that they were heard in.
 */
class Tracks(val pieces: List<Piece>) {
    /** [length] samples of the recording, from [from] on, that lie at [at] in the tracks. */
    class Part(val at: Long, val from: Long, val length: Int)

    /** From [begin] to [end] in the tracks. */
    class Piece(val voice: Int, val begin: Long, val end: Long, val parts: List<Part>)

    /** Whose words are heard between two moments of the tracks, and when they were said; all in milliseconds. */
    fun place(startMs: Long, endMs: Long): Turn {
        val middle = (startMs + endMs) * PER_MS / 2
        val after = pieces.binarySearch { if (it.end <= middle) -1 else if (it.begin > middle) 1 else 0 }
        val piece = pieces[(if (after < 0) -after - 1 else after).coerceAtMost(pieces.lastIndex)]
        val part = piece.parts.minBy { max(it.at - middle, max(middle - it.at - it.length, 0)) }
        val place = { ms: Long -> (part.from + (ms * PER_MS - part.at).coerceIn(0, part.length.toLong())) / PER_MS }
        return Turn(piece.voice, place(startMs), place(endMs))
    }

    private companion object {
        const val PER_MS = SAMPLE_RATE / 1000L
    }
}

/**
 * Makes the [Tracks] of a recording. Where somebody speaks alone, their track is the recording itself. Where others
 * speak at the same time, the two voices are pulled apart first; without a [splitter] both are heard in both tracks.
 *
 * Counted on made-up Greek conversations with a lot of talking at the same time, the small Cohere got 17 of 100 words
 * wrong this way in place of 32, and of the words that somebody else was talking over it found 75 of 100 in place of 39.
 */
class TrackMaker(private val splitter: VoiceSplit?, private val sense: VoiceSense) {
    private val fbank = Fbank()

    /** Four seconds, from the frame [from] on, in which two voices are heard at once. */
    private class Window(val from: Int, val first: Int, val second: Int)

    /** A stretch of the recording in which a voice speaks, in frames. */
    private class Stretch(val voice: Int, val from: Int, val until: Int)

    private lateinit var audio: WavFile
    private lateinit var who: Diarization

    /** How many windows have been pulled apart, which is nearly all of the work, and who wants to know. */
    private var done = 0
    private var told: (Int) -> Unit = {}

    /** The voices of the latest windows, each in the order of the window. */
    private val known = object : LinkedHashMap<Window, List<FloatArray>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Window, List<FloatArray>>) = size > KEPT_WINDOWS
    }

    suspend fun make(audio: WavFile, who: Diarization, target: File, onProgress: (Float) -> Unit = {}): Tracks {
        this.audio = audio
        this.who = who
        val windows = if (splitter == null) emptyList() else windows()
        val plan = plan()
        done = 0
        // A window may have been forgotten by the time that the other one of its voices comes up.
        told = { onProgress(min(1f, (it + 1f) / (windows.size + 1))) }
        val pieces = ArrayList<Tracks.Piece>()
        val noise = Random(0)
        WavWriter(target).use { out ->
            for (stretches in plan) {
                val begin = out.samples
                val sound = ArrayList<FloatArray>()
                val parts = ArrayList<Tracks.Part>()
                var at = begin
                // Not quite silent, as no room is.
                val quiet = { length: Int, loud: Float -> FloatArray(length) { noise.nextGaussian().toFloat() * loud * 0.03f }.also { sound += it; at += it.size } }
                val own = stretches.map { sound(it, windows) }
                val loud = loudness(own)
                for ((n, stretch) in stretches.withIndex()) {
                    quiet(if (n == 0) LEAD else GAP, loud)
                    parts += Tracks.Part(at, stretch.from.toLong() * SHIFT, own[n].size)
                    sound += own[n]
                    at += own[n].size
                }
                quiet(LEAD, loud)
                write(out, sound, loud)
                pieces += Tracks.Piece(stretches.first().voice, begin, out.samples, parts)
            }
        }
        return Tracks(pieces)
    }

    /** The windows in which voices have to be pulled apart. */
    private fun windows(): List<Window> {
        val presence = who.presence
        val voices = 0 until presence.voices
        val speaking = { frame: Int -> voices.count { presence[it, frame] > ACTIVE } }
        val regions = ArrayList<IntArray>()
        for (f in 0 until presence.frames) {
            if (speaking(f) < 2) continue
            val last = regions.lastOrNull()
            // Where it begins and ends, and for how much of it they really speak together.
            if (last != null && f - last[1] <= NEAR) { last[1] = f + 1; last[2]++ } else regions += intArrayOf(f, f + 1, 1)
        }
        val starts = ArrayList<Int>()
        for ((begin, end, together) in regions) {
            if (together < SHORTEST) continue
            val last = starts.lastOrNull()
            if (last != null && begin >= last + 30 && end + 30 <= last + WINDOW) continue
            val length = end - begin + 2 * AROUND
            if (length <= WINDOW) {
                starts += (begin + end - WINDOW) / 2
            } else {
                val count = ceil((length - WINDOW) / 300.0).toInt() + 1
                for (i in 0 until count) starts += begin - AROUND + ((length - WINDOW).toLong() * i / (count - 1)).toInt()
            }
        }
        return starts.map { it.coerceIn(0, max(0, presence.frames - WINDOW)) }.distinct().mapNotNull { from ->
            val counts = IntArray(presence.voices)
            for (f in from until min(from + WINDOW, presence.frames)) if (speaking(f) > 1) for (voice in voices) if (presence[voice, f] > ACTIVE) counts[voice]++
            val (first, second) = voices.sortedByDescending { counts[it] }
            if (counts[second] == 0) null else Window(from, first, second)
        }
    }

    /** Which stretches of the recording come together in one piece. The pieces are in the order in which they begin. */
    private fun plan(): List<List<Stretch>> {
        val open = HashMap<Int, ArrayList<Stretch>>()
        val closed = ArrayList<List<Stretch>>()
        for (stretch in (0 until who.presence.voices).flatMap(::stretches).sortedBy { it.from }) {
            val piece = open[stretch.voice]
            val length = piece?.sumOf { it.until - it.from + GAP / SHIFT } ?: 0
            if (piece != null && length + stretch.until - stretch.from <= LONGEST && stretch.until - piece.first().from <= WIDEST) {
                piece += stretch
            } else {
                if (piece != null) closed += piece
                open[stretch.voice] = arrayListOf(stretch)
            }
        }
        return (closed + open.values).sortedBy { it.first().from }
    }

    /** Where a voice speaks, with a little around it. Whoever speaks on and on is interrupted where they are quietest. */
    private fun stretches(voice: Int): List<Stretch> {
        val presence = who.presence
        val runs = ArrayList<IntArray>()
        for (f in 0 until presence.frames) {
            if (presence[voice, f] <= ACTIVE) continue
            val last = runs.lastOrNull()
            if (last != null && f - last[1] <= HOLE) { last[1] = f + 1; last[2]++ } else runs += intArrayOf(f, f + 1, 1)
        }
        val out = ArrayList<Stretch>()
        for ((begin, end, speech) in runs) {
            if (speech < SHORTEST) continue
            var from = max(0, begin - BEFORE)
            val until = min(presence.frames, end + BEHIND)
            while (until - from > LONGEST) {
                val cut = quietest(from + LONGEST / 2, from + LONGEST)
                out += Stretch(voice, from, cut)
                from = cut
            }
            out += Stretch(voice, from, until)
        }
        return out
    }

    /** The middle of the quietest fifth of a second between two frames. */
    private fun quietest(from: Int, until: Int): Int {
        val sound = audio.read(from.toLong() * SHIFT, (until - from) * SHIFT)
        val power = FloatArray(until - from) { f -> power(sound, f) }
        return (10 until power.size - 10).minBy { f -> (f - 10 until f + 10).sumOf { power[it].toDouble() } } + from
    }

    /** What one voice says in this stretch. */
    private suspend fun sound(stretch: Stretch, windows: List<Window>): FloatArray {
        val presence = who.presence
        val frames = stretch.until - stretch.from
        val sound = audio.read(stretch.from.toLong() * SHIFT, frames * SHIFT)
        val others = BooleanArray(frames)
        for (i in -MARGIN until frames + MARGIN) {
            val f = stretch.from + i
            if (f !in 0 until presence.frames || (0 until presence.voices).none { it != stretch.voice && presence[it, f] > HEARD }) continue
            for (k in max(0, i - MARGIN)..min(frames - 1, i + MARGIN)) others[k] = true
        }
        val mine = windows.filter { (it.first == stretch.voice || it.second == stretch.voice) && it.from < stretch.until && it.from + WINDOW > stretch.from }
        if (mine.isEmpty() || others.none { it }) return sound

        val own = FloatArray(sound.size)
        val weight = FloatArray(sound.size)
        for (window in mine) {
            val voice = split(window, splitter!!)[if (window.first == stretch.voice) 0 else 1]
            val shift = (window.from - stretch.from) * SHIFT
            for (i in max(0, -shift) until min(voice.size, sound.size - shift)) {
                own[i + shift] += voice[i] * fade[i]
                weight[i + shift] += fade[i]
            }
        }
        // From the recording to the voice and back again within two hundredths of a second.
        val apart = { i: Int -> i.coerceIn(0, sound.size - 1).let { others[it / SHIFT] && weight[it] > 0 } }
        var sum = (1 - SHIFT..SHIFT).count(apart)
        for (i in sound.indices) {
            if (i > 0) {
                if (apart(i + SHIFT)) sum++
                if (apart(i - SHIFT)) sum--
            }
            if (sum > 0 && weight[i] > 0) sound[i] += (own[i] / weight[i] - sound[i]) * sum / (2 * SHIFT)
        }
        return sound
    }

    /** The two voices of a window by themselves, in its order. */
    private suspend fun split(window: Window, splitter: VoiceSplit): List<FloatArray> {
        known[window]?.let { return it }
        coroutineContext.ensureActive()
        val sound = audio.read(window.from.toLong() * SHIFT, WINDOW * SHIFT)
        // The network knows sounds of about this loudness.
        val gain = LOUD / max(1e-6f, loudness(listOf(sound)))
        for (i in sound.indices) sound[i] *= gain
        val (one, other) = splitter.split(sound)
        val voices = if (firstIsFirst(window, one, other)) listOf(one, other) else listOf(other, one)
        for (voice in voices) for (i in voice.indices) voice[i] /= gain
        known[window] = voices
        told(++done)
        return voices
    }

    /** Whether [one] is the first voice of the window: it is louder where only that one speaks, and quieter where only the second one does. */
    private fun firstIsFirst(window: Window, one: FloatArray, other: FloatArray): Boolean {
        val presence = who.presence
        var score = 0f
        var alone = 0
        for (f in 0 until min(WINDOW, presence.frames - window.from)) {
            val first = presence[window.first, window.from + f] > ACTIVE
            val second = presence[window.second, window.from + f] > ACTIVE
            if (first == second) continue
            val louder = ln(power(one, f) + 1e-9f) - ln(power(other, f) + 1e-9f)
            score += if (first) louder else -louder
            alone++
        }
        if (alone < ENOUGH_ALONE) {
            // They speak together nearly all the time. Then it depends on how they sound.
            val (first, second) = listOf(window.first, window.second).map { who.voices[it].vector }
            val (a, b) = listOf(one, other).map { sense.embed(fbank.compute(it).asList()) }
            score += 60 * (dot(a, first) - dot(b, first) - dot(a, second) + dot(b, second))
        }
        return score >= 0
    }

    private fun power(sound: FloatArray, frame: Int): Float {
        var sum = 0f
        for (i in frame * SHIFT until (frame + 1) * SHIFT) sum += sound[i] * sound[i]
        return sum / SHIFT
    }

    private fun loudness(sounds: List<FloatArray>): Float {
        var sum = 0.0
        for (sound in sounds) for (v in sound) sum += v * v
        return sqrt(sum / sounds.sumOf { it.size }.coerceAtLeast(1)).toFloat()
    }

    private fun write(out: WavWriter, sound: List<FloatArray>, loud: Float) {
        val top = sound.maxOf { part -> part.maxOfOrNull { abs(it) } ?: 0f }
        val gain = min(LOUD / max(1e-6f, loud), 0.98f / max(1e-6f, top))
        for (part in sound) out.write(ShortArray(part.size) { (part[it] * gain * 32767).roundToInt().toShort() })
    }

    private companion object {
        /** Samples in a frame, of which there are a hundred in a second. All the other times are in frames. */
        const val SHIFT = SAMPLE_RATE / 100
        const val WINDOW = Separator.LENGTH / SHIFT

        const val ACTIVE = 0.5f

        /** Somebody else may be heard already, if not yet for sure. */
        const val HEARD = 0.3f
        const val MARGIN = 6

        const val SHORTEST = 12
        const val NEAR = 60
        const val AROUND = 50
        const val HOLE = 40
        const val BEFORE = 12
        const val BEHIND = 16
        const val ENOUGH_ALONE = 40

        /** What the hearing models take in at once, and how much of the conversation that may come from. */
        const val LONGEST = 2_800
        const val WIDEST = 18_000

        /** Samples between the stretches of a piece, and at its ends. */
        const val GAP = SAMPLE_RATE / 2
        const val LEAD = SAMPLE_RATE / 5

        const val LOUD = 0.05f
        const val KEPT_WINDOWS = 64

        val fade = FloatArray(Separator.LENGTH) { (sin(PI * (it + 0.5) / Separator.LENGTH) + 0.02).toFloat() }
    }
}

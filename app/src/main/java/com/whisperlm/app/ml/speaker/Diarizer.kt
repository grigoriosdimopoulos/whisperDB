package com.whisperlm.app.ml.speaker

import com.whisperlm.app.core.audio.SAMPLE_RATE
import com.whisperlm.app.core.audio.WavFile
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.ensureActive

/** A stretch of time in which one voice speaks. Turns of different voices may overlap. */
data class Turn(val speaker: Int, val startMs: Long, val endMs: Long)

/** How likely each voice speaks, for every hundredth of a second of a recording. */
class Presence(val voices: Int, private val values: ByteArray) {
    val frames: Int get() = if (voices == 0) 0 else values.size / voices

    operator fun get(voice: Int, frame: Int): Float = (values[frame * voices + voice].toInt() and 0xFF) / 255f

    /** On average between two moments. */
    fun mean(voice: Int, from: Int, until: Int): Float {
        var sum = 0
        for (f in from until until) sum += values[f * voices + voice].toInt() and 0xFF
        return sum / 255f / (until - from).coerceAtLeast(1)
    }

    companion object {
        /** For voices that are known to speak in these [turns] and nowhere else. */
        fun of(turns: List<Turn>, voices: Int, frames: Int): Presence {
            val values = ByteArray(voices * frames)
            for (turn in turns) for (f in (turn.startMs / 10).toInt() until min(frames, (turn.endMs / 10).toInt())) values[f * voices + turn.speaker] = -1
            return Presence(voices, values)
        }
    }
}

/** Who speaks when, with speakers numbered in order of appearance, and how each of them sounds. */
class Diarization(val turns: List<Turn>, val voices: List<VoicePrint>, val presence: Presence) {
    companion object {
        /** Nobody can tell the voices apart. */
        val NONE = Diarization(emptyList(), emptyList(), Presence(0, ByteArray(0)))
    }
}

/**
 * Finds out who speaks when. A network goes through the recording once, half a minute at a time, and says for every
 * hundredth of a second how likely each voice speaks. It knows the voices again by what it kept of them, so they need
 * not be matched afterwards, and it hears more than one at the same time.
 */
class Diarizer(private val models: VoiceSense) {
    private val fbank = Fbank()
    private val bands = MelBands()

    /** What is known so far of how somebody sounds. */
    private class Sound {
        val sum = FloatArray(512)
        var frames = 0

        fun add(vector: FloatArray, count: Int) {
            val weight = sqrt(count.toFloat())
            for (i in sum.indices) sum[i] += vector[i] * weight
            frames += count
        }
    }

    suspend fun diarize(audio: WavFile, onProgress: (Float) -> Unit = {}): Diarization {
        val frames = (audio.samples / MelBands.SHIFT).toInt()
        val likely = ByteArray(frames * VOICES)
        val alone = List(VOICES) { Sound() }
        val mixed = List(VOICES) { Sound() }
        val memory = VoiceMemory()
        for (from in 0 until frames step PART) {
            coroutineContext.ensureActive()
            val until = min(frames, from + PART)
            // A little of what comes afterwards helps with the end of this part.
            val rows = min(frames, from + PART + AHEAD) - from
            val sound = audio.read(from.toLong() * MelBands.SHIFT - MelBands.BEFORE, MelBands.needed(rows))
            val before = memory.traces
            val impression = models.listen(bands.compute(sound, rows), before)
            val remembered = before.size / VoiceMemory.WIDTH
            val moments = (until - from + SpeakerModels.FRAMES - 1) / SpeakerModels.FRAMES

            val first = remembered * SpeakerModels.FRAMES * VOICES
            for (i in 0 until (until - from) * VOICES) likely[from * VOICES + i] = (impression.likely[first + i] * 255).roundToInt().toByte()
            memory.add(impression.traces.copyOf(moments * VoiceMemory.WIDTH), perMoment(impression.likely, remembered + moments), impression.silence)
            remember(Presence(VOICES, likely), from, until, sound, alone, mixed)
            onProgress(until.toFloat() / frames)
        }
        settle(likely)
        return number(Presence(VOICES, likely), alone, mixed)
    }

    /** Voice print of a recording in which one person speaks, or null if there is too little speech. */
    suspend fun voicePrint(audio: WavFile): VoicePrint? = diarize(audio).voices.maxByOrNull { it.speechMs }?.takeIf { it.speechMs >= 3_000 }

    private fun perMoment(likely: FloatArray, moments: Int) = FloatArray(moments * VOICES) { i ->
        val first = i / VOICES * SpeakerModels.FRAMES * VOICES + i % VOICES
        var sum = 0f
        for (f in 0 until SpeakerModels.FRAMES) sum += likely[first + f * VOICES]
        sum / SpeakerModels.FRAMES
    }

    /** Takes the prints of the voices in this part from the moments when each of them speaks alone, and in a pinch from the others too. */
    private fun remember(presence: Presence, from: Int, until: Int, sound: FloatArray, alone: List<Sound>, mixed: List<Sound>) {
        val active = Array(until - from) { f -> (0 until VOICES).filter { presence[it, from + f] > ACTIVE } }
        val who = active.flatMap { it }.distinct()
        if (who.isEmpty()) return
        val features = fbank.compute(sound)
        // A window of these features begins BEFORE - 1 samples ahead of the frame, so that it is centred on it like the others.
        val last = min(active.size, features.size)
        for (voice in who) {
            val clear = (0 until last).filter { active[it].size == 1 && active[it][0] == voice }
            if (clear.size >= MIN_FRAMES) alone[voice].add(models.embed(clear.map { features[it] }), clear.size)
            val any = (0 until last).filter { voice in active[it] }
            if (any.size >= MIN_FRAMES && alone[voice].frames < ENOUGH_FRAMES && any.size > clear.size) mixed[voice].add(models.embed(any.map { features[it] }), any.size)
        }
    }

    /**
     * Of somebody who sits far from the phone the network is often not sure, although it knows whom it hears. But what
     * is nobody's is not listened to. So where no voice is certain the likeliest one speaks, if that is at all likely.
     * Only voices that are certain somewhere else count.
     */
    private fun settle(likely: ByteArray) {
        val presence = Presence(VOICES, likely)
        val known = (0 until VOICES).filter { turns(presence, it).isNotEmpty() }
        if (known.isEmpty()) return
        val likeliest = IntArray(presence.frames) { f ->
            if (known.any { presence[it, f] > ACTIVE }) return@IntArray -1
            known.maxBy { presence.mean(it, max(0, f - NEARBY), min(presence.frames, f + NEARBY + 1)) }.takeIf { presence[it, f] > LIKELY } ?: -1
        }
        for ((f, voice) in likeliest.withIndex()) if (voice >= 0) likely[f * VOICES + voice] = BARELY
    }

    /** Leaves out the numbers that nobody was given, and gives the others in the order in which the voices came. */
    private fun number(presence: Presence, alone: List<Sound>, mixed: List<Sound>): Diarization {
        val turns = (0 until VOICES).flatMap { turns(presence, it) }.sortedBy { it.startMs }
        val order = turns.map { it.speaker }.distinct()
        val renumbered = turns.map { it.copy(speaker = order.indexOf(it.speaker)) }
        val values = ByteArray(presence.frames * order.size) { (presence[order[it % order.size], it / order.size] * 255).roundToInt().toByte() }
        val prints = order.mapIndexed { index, voice ->
            val sound = if (alone[voice].frames >= ENOUGH_FRAMES || mixed[voice].frames == 0) alone[voice] else mixed[voice]
            VoicePrint(sound.sum.normalized(), renumbered.filter { it.speaker == index }.sumOf { it.endMs - it.startMs })
        }
        return Diarization(renumbered, prints, Presence(order.size, values))
    }

    /** The stretches in which a voice speaks, without the tiny holes and blips. */
    private fun turns(presence: Presence, voice: Int): List<Turn> {
        val out = ArrayList<Turn>()
        var start = -1
        for (f in 0..presence.frames) {
            val on = f < presence.frames && presence[voice, f] > ACTIVE
            if (on && start < 0) start = f
            if (!on && start >= 0) {
                val last = out.lastOrNull()
                if (last != null && start * 10L - last.endMs <= MAX_HOLE_MS) {
                    out[out.lastIndex] = last.copy(endMs = f * 10L)
                } else {
                    out += Turn(voice, start * 10L, f * 10L)
                }
                start = -1
            }
        }
        return out.filter { it.endMs - it.startMs >= MIN_TURN_MS }
    }

    private companion object {
        const val VOICES = VoiceMemory.VOICES

        /** Hundredths of a second that the network is given at once, and how many more it may look ahead: what it was trained with. */
        const val PART = 340 * SpeakerModels.FRAMES
        const val AHEAD = 40 * SpeakerModels.FRAMES

        const val ACTIVE = 0.5f

        /** Enough where nobody is [ACTIVE]. Who is likeliest is seen over a quarter of a second. */
        const val LIKELY = 0.2f
        const val NEARBY = 12

        /** The least that is more than [ACTIVE]. */
        const val BARELY = 128.toByte()

        const val MIN_FRAMES = 30
        const val ENOUGH_FRAMES = 100
        const val MAX_HOLE_MS = 300L
        const val MIN_TURN_MS = 150L
    }
}

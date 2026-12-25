package com.whisperlm.app.ml.speaker

import com.whisperlm.app.core.audio.SAMPLE_RATE
import com.whisperlm.app.core.audio.WavFile
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.ensureActive

/** A stretch of time in which one voice speaks. */
data class Turn(val speaker: Int, val startMs: Long, val endMs: Long)

/** Who speaks when, with speakers numbered in order of appearance, and how each of them sounds. */
class Diarization(val turns: List<Turn>, val voices: List<VoicePrint>)

/**
 * Finds out who speaks when. The recording is read in overlapping windows of ten
 * seconds; in each window up to three voices are told apart, and afterwards the
 * voices of all windows are matched with each other.
 *
 * The constants were chosen by measuring against reference data (meetings recorded
 * with a distant microphone, debates, interviews).
 */
class Diarizer(private val models: VoiceSense) {
    private val fbank = Fbank()

    private class LocalVoice(val window: Int, val slot: Int, val frames: Int, val vector: FloatArray) {
        var group = 0
    }

    suspend fun diarize(audio: WavFile, onProgress: (Float) -> Unit = {}): Diarization {
        val samples = audio.samples
        // Finer steps are more exact; for long recordings the wider ones are good enough.
        val hop = if (samples > LONG_RECORDING) HOP * 2 else HOP
        val windows = maxOf(1, ceil((samples - SpeakerModels.WINDOW) / hop.toDouble()).toInt() + 1)
        val activity = ArrayList<ByteArray>(windows)
        val voices = ArrayList<LocalVoice>()
        for (w in 0 until windows) {
            coroutineContext.ensureActive()
            val sound = audio.read(w.toLong() * hop, SpeakerModels.WINDOW)
            val active = models.activity(sound)
            activity += active
            if (active.any { it.toInt() != 0 }) voices += localVoices(w, active, sound)
            onProgress((w + 1f) / windows)
        }
        if (voices.isEmpty()) return Diarization(emptyList(), emptyList())
        coroutineContext.ensureActive()

        val centers = findGroups(voices, windows, windows * SpeakerModels.WINDOW / maxOf(samples, SpeakerModels.WINDOW.toLong()).toFloat())
        for ((_, together) in voices.groupBy { it.window }) {
            val groups = Clustering.assign(together.map { voice -> FloatArray(centers.size) { dot(voice.vector, centers[it]) } })
            together.forEachIndexed { i, voice -> voice.group = groups[i] }
        }
        return number(timeline(activity, voices, centers.size, hop, samples), voices, centers.size)
    }

    /** Voice print of a recording in which only one person speaks, or null if there is too little speech. */
    fun voicePrint(audio: WavFile): VoicePrint? {
        val sums = FloatArray(512)
        var frames = 0
        var at = 0L
        while (at < audio.samples) {
            val sound = audio.read(at, SpeakerModels.WINDOW)
            val active = models.activity(sound)
            // Whoever speaks most in this window is the owner of the voice.
            val slot = (0..2).maxBy { s -> active.count { it.toInt() shr s and 1 == 1 } }
            localVoices(0, active, sound).firstOrNull { it.slot == slot }?.let { voice ->
                val weight = sqrt(voice.frames.toFloat())
                for (i in sums.indices) sums[i] += voice.vector[i] * weight
                frames += voice.frames
            }
            at += SpeakerModels.WINDOW
        }
        if (frames < 300) return null
        return VoicePrint(sums.normalized(), frames * 10L)
    }

    /** Voice prints of the voices in one window, from the moments when each of them speaks alone. */
    private fun localVoices(window: Int, active: ByteArray, sound: FloatArray): List<LocalVoice> {
        val features = fbank.compute(sound)
        return (0..2).mapNotNull { slot ->
            val own = features.filterIndexed { i, _ ->
                val center = i * Fbank.SHIFT + Fbank.WINDOW / 2
                val frame = ((center - SpeakerModels.FRAME_CENTER) / SpeakerModels.FRAME_SHIFT.toFloat()).roundToInt()
                active[frame.coerceIn(0, SpeakerModels.FRAMES - 1)].toInt() == 1 shl slot
            }
            if (own.size < MIN_FRAMES) null else LocalVoice(window, slot, own.size, models.embed(own))
        }
    }

    /**
     * Groups the reliable voice prints and returns the centre of each group that is big enough to be a person.
     *
     * @param overlap how many windows see the same moment, on average
     */
    private fun findGroups(voices: List<LocalVoice>, windows: Int, overlap: Float): List<FloatArray> {
        var reliable = voices.filter { it.frames >= RELIABLE_FRAMES }
        if (reliable.size < 3) reliable = voices.sortedByDescending { it.frames }.take(3)
        if (reliable.size > MAX_GROUPED) reliable = reliable.sortedByDescending { it.frames }.take(MAX_GROUPED)
        val groups = Clustering.group(reliable.map { it.vector }, MIN_SIMILARITY)

        // Every moment is seen by several windows; count it once.
        val seconds = { list: List<LocalVoice> -> list.sumOf { it.frames } / 100f / overlap }
        val members = reliable.withIndex().groupBy({ groups[it.index] }, { it.value }).values
        val needed = (seconds(reliable) * 0.03f).coerceIn(1.5f, 4f)
        // A voice that only one window has heard is a mistake, unless there were hardly any others.
        val often = if (windows < ENOUGH_WINDOWS) 1 else 2
        val people = members.filter { it.size >= often && seconds(it) >= needed }.ifEmpty { listOf(members.maxBy(seconds)) }
        return people.map(::center)
    }

    private fun center(voices: List<LocalVoice>): FloatArray {
        val sum = FloatArray(voices.first().vector.size)
        for (voice in voices) {
            val weight = sqrt(voice.frames.toFloat())
            for (i in sum.indices) sum[i] += voice.vector[i] * weight
        }
        return sum.normalized()
    }

    /** Lets the overlapping windows vote on who is active in each frame. */
    private fun timeline(activity: List<ByteArray>, voices: List<LocalVoice>, groups: Int, hop: Int, samples: Long): Array<BooleanArray> {
        val frames = (samples / SpeakerModels.FRAME_SHIFT).toInt() + 1
        val votes = Array(groups) { ShortArray(frames) }
        val speaking = ShortArray(frames)
        val windows = ShortArray(frames)
        val groupOf = HashMap<Pair<Int, Int>, Int>()
        for (voice in voices) groupOf[voice.window to voice.slot] = voice.group

        for ((w, active) in activity.withIndex()) {
            val offset = (w.toLong() * hop / SpeakerModels.FRAME_SHIFT.toDouble()).roundToInt()
            val slots = IntArray(3) { groupOf[w to it] ?: -1 }
            for (i in active.indices) {
                val f = offset + i
                if (f >= frames) break
                windows[f]++
                val bits = active[i].toInt()
                speaking[f] = (speaking[f] + bits.countOneBits()).toShort()
                for (slot in 0..2) {
                    val group = slots[slot]
                    if (bits shr slot and 1 == 0 || group < 0) continue
                    // Two local voices of the same person count once.
                    val counted = (0 until slot).any { slots[it] == group && bits shr it and 1 == 1 }
                    if (!counted) votes[group][f]++
                }
            }
        }

        val result = Array(groups) { BooleanArray(frames) }
        for (f in 0 until frames) {
            if (windows[f] <= 0) continue
            var count = (speaking[f].toFloat() / windows[f]).roundToInt()
            while (count-- > 0) {
                val winner = (0 until groups).filter { !result[it][f] && votes[it][f] > 0 }.maxByOrNull { votes[it][f] } ?: break
                result[winner][f] = true
            }
        }
        return result
    }

    private fun number(timeline: Array<BooleanArray>, voices: List<LocalVoice>, groups: Int): Diarization {
        val turns = (0 until groups).flatMap { group -> turns(group, timeline[group]) }.sortedBy { it.startMs }
        val order = turns.map { it.speaker }.distinct()
        val renumbered = turns.map { it.copy(speaker = order.indexOf(it.speaker)) }
        val prints = order.mapIndexed { index, group ->
            VoicePrint(center(voices.filter { it.group == group }), renumbered.filter { it.speaker == index }.sumOf { it.endMs - it.startMs })
        }
        return Diarization(renumbered, prints)
    }

    /** Active frames as stretches of time, without the tiny holes and blips. */
    private fun turns(group: Int, active: BooleanArray): List<Turn> {
        val out = ArrayList<Turn>()
        val ms = { frame: Int -> frame.toLong() * SpeakerModels.FRAME_SHIFT * 1000 / SAMPLE_RATE + SpeakerModels.FRAME_CENTER / 32 }
        var start = -1
        for (f in 0..active.size) {
            val on = f < active.size && active[f]
            if (on && start < 0) start = f
            if (!on && start >= 0) {
                val last = out.lastOrNull()
                if (last != null && ms(start) - last.endMs <= MAX_HOLE_MS) {
                    out[out.lastIndex] = last.copy(endMs = ms(f))
                } else {
                    out += Turn(group, ms(start), ms(f))
                }
                start = -1
            }
        }
        return out.filter { it.endMs - it.startMs >= MIN_TURN_MS }
    }

    private companion object {
        const val HOP = 40_000
        const val LONG_RECORDING = 40L * 60 * SAMPLE_RATE

        /** Hundredths of a second of speech. */
        const val MIN_FRAMES = 30
        const val RELIABLE_FRAMES = 100

        const val MIN_SIMILARITY = 0.42f
        const val ENOUGH_WINDOWS = 6
        const val MAX_GROUPED = 3000
        const val MAX_HOLE_MS = 350L
        const val MIN_TURN_MS = 180L
    }
}

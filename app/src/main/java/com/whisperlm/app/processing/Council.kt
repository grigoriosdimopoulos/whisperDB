package com.whisperlm.app.processing

import com.whisperlm.app.core.text.Phonetics
import com.whisperlm.app.ml.whisper.Reading
import com.whisperlm.app.ml.whisper.Transcript
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.Word
import kotlin.math.max

/** What another hearing model wrote about the same recording. Its [say] is what a reading loses, in nats, for every word that it heard differently. */
internal class Witness(val words: List<Word>, val say: Float)

/**
 * Several models settle together what one of them wrote. The one that hears best hands over its text and, for every
 * piece it was not sure of, the other ways in which it could be read. The other hearing models have listened to the
 * same recording, each on its own, and say which reading is closest to what they heard. The brain says which one makes
 * sense. Nobody brings in words of their own, with one exception: in the place of a word that no dictionary has comes
 * one that exists, when another model heard it there and it sounds almost the same.
 *
 * That is less than letting them all write one text together, and there is a reason for it. Counted on Greek
 * recordings, from near and from far, an average of what two models expect next and a majority of two against one both
 * made more mistakes than the best model alone: the weaker ones overrule it where it is right. What can be gained this
 * way is little, too: in 3828 words the large model made 281 mistakes with the small one and the brain in place of 285,
 * and two small ones 432 in place of 440, for the time of all of them.
 *
 * @property weigh how likely the brain finds each of some texts after what was said before; null when there is no brain
 */
internal class Council(private val weigh: (suspend (before: String, texts: List<String>) -> FloatArray?)? = null) {

    /**
     * @property changes how many places of the text are different now
     * @property judged the brain had its say
     */
    class Outcome(val transcript: Transcript, val changes: Int, val judged: Boolean)

    /** How often in a row the brain has given no answer. Then it is not asked any more: waking it takes a while. */
    private var unanswered = 0
    private var judged = false

    suspend fun settle(own: Transcript, witnesses: List<Witness>, report: (Float) -> Unit = {}): Outcome {
        val segments = ArrayList<TranscriptSegment>(own.segments.size)
        var changes = 0
        var at = 0
        for ((i, doubt) in own.doubts.withIndex()) {
            while (at < doubt.first) segments += own.segments[at++]
            // Readings that differ in nothing but commas are one.
            val readings = doubt.readings.distinctBy { Phonetics.words(it.text.lowercase()) }
            val best = if (readings.size > 1) choose(readings, witnesses, before(segments)) else 0
            if (best > 0) changes++
            segments += readings[best].segments
            at += doubt.readings.first().segments.size
            report((i + 1f) / own.doubts.size)
        }
        while (at < own.segments.size) segments += own.segments[at++]
        val text = segments.map { segment ->
            if (segment.words.none { it.strange }) return@map segment
            segment.copy(words = segment.words.map { word -> inPlaceOf(word, witnesses)?.also { changes++ } ?: word })
        }
        return Outcome(own.copy(segments = text, doubts = emptyList()), changes, judged)
    }

    /** Which of the readings is taken; the first one when nobody has a reason against it. */
    private suspend fun choose(readings: List<Reading>, witnesses: List<Witness>, before: String): Int {
        val from = readings.first().segments.first().startMs - AROUND_MS
        val until = readings.first().segments.last().endMs + AROUND_MS
        val heard = witnesses.map { w -> w.say to w.words.filter { it.endMs > from && it.startMs < until }.flatMap { plain(it.text) } }.filter { it.second.isNotEmpty() }
        val worth = readings.map { reading ->
            val words = plain(reading.text)
            reading.score - heard.sumOf { (say, others) -> say.toDouble() * apart(words, others) }
        }
        // The brain is slow, and need not read what it could not help.
        val close = readings.indices.filter { worth[it] >= worth.max() - CLOSE }
        val sense = if (close.size > 1 && unanswered < 2 && weigh != null) {
            weigh.invoke(before, close.map { " ${readings[it].text}" }).also { unanswered = if (it == null) unanswered + 1 else 0 }
        } else {
            null
        }
        if (sense == null) return readings.indices.maxBy { worth[it] }
        judged = true
        // Every word makes a text less likely, so the shortest one would win. What a word costs on average here is given back for each.
        val word = sense.first() / max(1, plain(readings[close.first()].text).size)
        return close.indices.maxBy { worth[close[it]] + SENSE * (sense[it] - word * plain(readings[close[it]].text).size) }.let { close[it] }
    }

    /** The last things that were said, so that the brain knows what the talk is about. */
    private fun before(segments: List<TranscriptSegment>): String {
        var first = segments.size
        var length = 0
        while (first > 0 && length < MEMORY) length += segments[--first].text.length
        return segments.subList(first, segments.size).joinToString(" ") { it.text }
    }

    /** What another model heard in the place of a word that does not exist, if that exists and sounds almost the same. */
    private fun inPlaceOf(word: Word, witnesses: List<Witness>): Word? {
        if (!word.strange) return null
        val sound = Phonetics.sound(word.text)
        if (sound.length < 4) return null
        // Names are in no dictionary, and one that only resembles them is the name of somebody else.
        val enough = if (word.text.first { it.isLetterOrDigit() }.isUpperCase()) 1f else ALIKE
        val other = witnesses.asSequence().flatMap { it.words }
            .filter { !it.strange && it.confidence >= SURE && it.endMs > word.startMs - NEAR_MS && it.startMs < word.endMs + NEAR_MS }
            .map { it to alike(sound, Phonetics.sound(it.text)) }.filter { it.second >= enough }.maxByOrNull { it.second }?.first ?: return null
        val first = word.text.indexOfFirst { it.isLetterOrDigit() }
        val last = word.text.indexOfLast { it.isLetterOrDigit() }
        val core = other.text.trim { !it.isLetterOrDigit() }
        // The commas and the capital letter belong to the sentence, and stay.
        val text = word.text.take(first) + (if (word.text[first].isUpperCase()) core.replaceFirstChar { it.uppercase() } else core) + word.text.drop(last + 1)
        return word.copy(text = text, confidence = other.confidence, strange = false)
    }

    companion object {
        /** What the opinion of the brain counts next to that of the ear. Far more of it, and it puts words that are common in the place of those that were said. */
        private const val SENSE = 0.2f

        /** Readings that are so much less likely than the best one that the brain never chose any of them, in nats. The most it made up for was one. */
        private const val CLOSE = 2.0

        /** The say of a witness: a Cohere Transcribe, and a Whisper, which gets every second word wrong from afar. */
        const val SHARP_SAY = 0.3f
        const val WHISPER_SAY = 0.1f

        private const val AROUND_MS = 3_000L
        private const val NEAR_MS = 400L
        private const val MEMORY = 300
        private const val SURE = 0.5f
        private const val ALIKE = 0.75f

        private fun plain(text: String): List<String> = Phonetics.words(Phonetics.plain(text))

        /** How many words of a text are different in that stretch of another one which fits it best. */
        internal fun apart(text: List<String>, other: List<String>): Int = distance(text, other, anywhere = true)

        /** How much alike two words sound, from 0 to 1. */
        internal fun alike(a: String, b: String): Float = 1 - distance(a.toList(), b.toList(), anywhere = false) / max(1, max(a.length, b.length)).toFloat()

        private fun <T> distance(a: List<T>, b: List<T>, anywhere: Boolean): Int {
            var above = IntArray(b.size + 1) { if (anywhere) 0 else it }
            for (i in a.indices) {
                val row = IntArray(b.size + 1)
                row[0] = i + 1
                for (j in b.indices) row[j + 1] = minOf(above[j] + if (a[i] == b[j]) 0 else 1, above[j + 1] + 1, row[j] + 1)
                above = row
            }
            return if (anywhere) above.min() else above.last()
        }
    }
}

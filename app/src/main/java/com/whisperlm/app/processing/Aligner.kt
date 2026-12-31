package com.whisperlm.app.processing

import com.whisperlm.app.data.ProcessedLine
import com.whisperlm.app.domain.WordMark
import com.whisperlm.app.ml.speaker.Tracks
import com.whisperlm.app.ml.speaker.Turn
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.Word
import kotlin.math.max
import kotlin.math.min

/**
 * Brings together what was said and who was speaking. Speech recognition does not
 * care about speakers, so one of its sentences may contain the end of one person's
 * sentence and the start of another's; it is split at the word where the voice changes.
 */
object Aligner {

    fun align(segments: List<TranscriptSegment>, turns: List<Turn>): List<ProcessedLine> {
        val words = segments.flatMap { it.words }.filter { it.text.isNotBlank() }
        val speakers = turns.maxOfOrNull { it.speaker + 1 } ?: 1
        val owner = if (speakers <= 1 || words.isEmpty()) IntArray(words.size) else owners(words, turns, speakers)
        return lines(words, owner, firstWords(segments)) { false }
    }

    /**
     * The same for words that were heard in the [tracks] of a recording. There it is known whose they are, and what two
     * people said at the same time stands in two lines, of which the one that began earlier comes first.
     */
    fun align(segments: List<TranscriptSegment>, tracks: Tracks): List<ProcessedLine> {
        val first = firstWords(segments)
        class Said(val voice: Int, val word: Word, val first: Boolean)
        val said = segments.flatMap { it.words }.filter { it.text.isNotBlank() }.map { word ->
            val place = tracks.place(word.startMs, word.endMs)
            Said(place.speaker, word.copy(startMs = place.startMs, endMs = place.endMs), word in first)
        }
        return said.groupBy { it.voice }.flatMap { (voice, own) ->
            val words = own.map { it.word }
            val others = said.filter { it.voice != voice }.map { it.word.startMs }.sorted().toLongArray()
            val between = { from: Long, until: Long -> others.count(from, until) }
            lines(words, IntArray(words.size) { voice }, own.filter { it.first }.mapTo(HashSet()) { it.word }) { (from, i) ->
                // Somebody else has said something. After a whole sentence, or in a long break, that comes in between.
                if (words[i - 1].endsSentence) between(words[from].startMs, words[i].startMs) > 0
                else between(words[i - 1].endMs, words[i].startMs) >= if (words[i].startMs - words[i - 1].endMs > 700) 1 else 3
            }
        }.sortedBy { it.startMs }
    }

    /** How many of these moments, which are in order, lie between two others. */
    private fun LongArray.count(from: Long, until: Long): Int {
        val place = { at: Long -> binarySearch(at).let { if (it < 0) -it - 1 else it } }
        return place(until) - place(from)
    }

    private fun firstWords(segments: List<TranscriptSegment>) = segments.mapNotNullTo(HashSet()) { s -> s.words.firstOrNull { it.text.isNotBlank() } }

    /**
     * @param first the words with which the hearing model has begun anew
     * @param interrupted whether a line that began with one word had better end before another one
     */
    private fun lines(words: List<Word>, owner: IntArray, first: Set<Word>, interrupted: (Pair<Int, Int>) -> Boolean): List<ProcessedLine> {
        if (words.isEmpty()) return emptyList()
        val lines = ArrayList<ProcessedLine>()
        var length = 0
        var from = 0
        fun close(until: Int) {
            lines += write(owner[from], words.subList(from, until + 1))
            length = 0
        }
        for (i in words.indices) {
            if (i > from) {
                val pause = words[i].startMs - words[i - 1].endMs
                val sentenceEnd = words[i - 1].endsSentence
                val longEnough = length > 60
                if (owner[i] != owner[from] || pause > 2_500 || (sentenceEnd && (pause > 900 || length > 200)) ||
                    (length > 320 && words[i] in first) || (longEnough && sentenceEnd && words[i] in first) || interrupted(from to i)
                ) {
                    close(i - 1)
                    from = i
                }
            }
            length += words[i].text.length
        }
        close(words.lastIndex)
        return lines
    }

    /** One line, with exactly one mark for every word in it. */
    private fun write(speaker: Int, words: List<Word>): ProcessedLine {
        val start = words.first().startMs
        val text = StringBuilder()
        val marks = ArrayList<WordMark>()
        var inside = false
        for (word in words) {
            // Usually a word brings its own space. Without one it is the rest of the word before.
            if (inside && !word.text[0].isWhitespace()) marks[marks.lastIndex] = marks.last().let { it.copy(confidence = min(it.confidence, word.confidence)) }
            for (c in word.text) {
                if (c.isWhitespace()) {
                    inside = false
                } else {
                    if (!inside) {
                        if (text.isNotEmpty()) text.append(' ')
                        marks += WordMark((word.startMs - start).toInt().coerceAtLeast(0), word.confidence)
                        inside = true
                    }
                    text.append(c)
                }
            }
        }
        return ProcessedLine(speaker, start, max(words.last().endMs, start), text.toString(), marks)
    }

    /**
     * The most plausible speaker of every word: close to what the voices say, but
     * changing hands costs something, and less after the end of a sentence. Without
     * that a cough or an «εεε» would tear sentences apart.
     */
    private fun owners(words: List<Word>, turns: List<Turn>, speakers: Int): IntArray {
        val cost = Array(words.size) { FloatArray(speakers) }
        val from = Array(words.size) { IntArray(speakers) }
        var firstTurn = 0
        for ((i, word) in words.withIndex()) {
            val start = word.startMs
            val end = max(word.endMs, start + 40)
            while (firstTurn < turns.size && turns[firstTurn].startMs < start - 60_000) firstTurn++
            val overlap = FloatArray(speakers)
            val distance = FloatArray(speakers) { Float.MAX_VALUE }
            for (t in max(0, firstTurn - 50) until turns.size) {
                val turn = turns[t]
                if (turn.startMs > end + 10_000) break
                overlap[turn.speaker] += max(0L, min(end, turn.endMs) - max(start, turn.startMs)).toFloat()
                distance[turn.speaker] = min(distance[turn.speaker], max(0L, max(turn.startMs - end, start - turn.endMs)).toFloat())
            }
            val length = (end - start).toFloat()
            for (s in 0 until speakers) {
                val fit = 1 - min(1f, overlap[s] / length)
                // Nobody seems to speak: whoever is nearest in time.
                cost[i][s] = if (overlap.any { it > 0 }) fit else min(1f, distance[s] / 2_000f)
            }
            if (i == 0) continue
            val afterSentence = words[i - 1].endsSentence || start - words[i - 1].endMs > 400
            val change = if (afterSentence) 0.4f else 1.3f
            val cheapest = cost[i - 1].indices.minBy { cost[i - 1][it] }
            for (s in 0 until speakers) {
                val stay = cost[i - 1][s]
                val move = cost[i - 1][cheapest] + change
                from[i][s] = if (stay <= move) s else cheapest
                cost[i][s] += min(stay, move)
            }
        }
        val owner = IntArray(words.size)
        owner[words.lastIndex] = cost.last().indices.minBy { cost.last()[it] }
        for (i in words.lastIndex downTo 1) owner[i - 1] = from[i][owner[i]]
        return owner
    }

    private val Word.endsSentence get() = text.trimEnd().lastOrNull() in SENTENCE_END

    private val SENTENCE_END = setOf('.', '!', '?', ';', '…', '·')
}

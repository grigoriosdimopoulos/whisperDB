package com.whisperlm.app.processing

import com.whisperlm.app.data.ProcessedLine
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
        if (words.isEmpty()) return emptyList()
        val speakers = turns.maxOfOrNull { it.speaker + 1 } ?: 1
        val owner = if (speakers <= 1) IntArray(words.size) else owners(words, turns, speakers)
        val segmentStarts = segments.mapNotNullTo(HashSet()) { s -> s.words.firstOrNull { it.text.isNotBlank() } }

        val lines = ArrayList<ProcessedLine>()
        val text = StringBuilder()
        var first = 0
        fun close(until: Int) {
            val clean = text.toString().trim()
            if (clean.isNotEmpty()) lines += ProcessedLine(owner[first], words[first].startMs, max(words[until].endMs, words[first].startMs), clean)
            text.clear()
        }
        for (i in words.indices) {
            if (i > first) {
                val pause = words[i].startMs - words[i - 1].endMs
                val sentenceEnd = words[i - 1].text.trimEnd().lastOrNull() in SENTENCE_END
                val longEnough = text.length > 60
                if (owner[i] != owner[first] || pause > 2_500 || (sentenceEnd && (pause > 900 || text.length > 200)) ||
                    (text.length > 320 && words[i] in segmentStarts) || (longEnough && sentenceEnd && words[i] in segmentStarts)
                ) {
                    close(i - 1)
                    first = i
                }
            }
            text.append(words[i].text)
        }
        close(words.lastIndex)
        return lines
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
            val afterSentence = words[i - 1].text.trimEnd().lastOrNull() in SENTENCE_END || start - words[i - 1].endMs > 400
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

    private val SENTENCE_END = setOf('.', '!', '?', ';', '…', '·')
}

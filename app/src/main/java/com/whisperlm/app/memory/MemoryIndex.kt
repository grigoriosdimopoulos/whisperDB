package com.whisperlm.app.memory

import com.whisperlm.app.core.text.Phonetics
import com.whisperlm.app.core.text.StopWords
import kotlin.math.ln

/** One spoken line as the search sees it. */
data class MemoryLine(
    val dialogueId: Long,
    val title: String,
    val recordedAt: Long,
    val startMs: Long,
    val endMs: Long,
    val speakerName: String,
    val personId: Long?,
    val text: String,
)

/** A few lines in a row about the same thing: the unit that is searched and quoted. */
class Passage(val lines: List<MemoryLine>) {
    val dialogueId: Long get() = lines.first().dialogueId
    val title: String get() = lines.first().title
    val recordedAt: Long get() = lines.first().recordedAt
    val startMs: Long get() = lines.first().startMs
    val people: Set<Long> = lines.mapNotNullTo(HashSet()) { it.personId }

    /** The moment in the real world when this was said. */
    val saidAt: Long get() = recordedAt + startMs
}

data class Hit(val passage: Passage, val score: Double)

/**
 * Full-text search over everything that was ever said (BM25), working on how
 * words sound and on their stems, so that inflection, accents, Greeklish and the
 * spelling mistakes of speech recognition do not hide a match.
 *
 * Immutable: a new one is built when the conversations change.
 */
class MemoryIndex(lines: List<MemoryLine>) {
    val passages: List<Passage> = split(lines)

    private class Posting(val passage: Int, val weight: Float)

    private val postings = HashMap<String, MutableList<Posting>>()
    private val lengths = FloatArray(passages.size)
    private val averageLength: Float

    init {
        for ((i, passage) in passages.withIndex()) {
            val counts = HashMap<String, Float>()
            for (line in passage.lines) {
                for (term in terms(line.text)) counts.merge(term, 1f, Float::plus)
            }
            lengths[i] = counts.values.sum()
            // Words of the title count too: people name a conversation after its subject.
            for (term in terms(passage.title)) counts.merge(term, 1f, Float::plus)
            for ((term, count) in counts) postings.getOrPut(term) { ArrayList() } += Posting(i, count)
        }
        averageLength = if (passages.isEmpty()) 1f else maxOf(1f, lengths.average().toFloat())
    }

    /** Scores every passage that shares a word with [terms], or one that means the same. Those in [exactly], like the names of people, stand only for themselves. */
    fun search(terms: Collection<String>, exactly: Collection<String> = emptyList(), accept: (Passage) -> Boolean = { true }): List<Hit> {
        val scores = HashMap<Int, Double>()
        val matched = HashMap<Int, Int>()
        for (term in terms.toSet()) {
            val list = (if (term in exactly) postings[term] ?: similar(term) else where(term)) ?: continue
            val idf = ln(1.0 + (passages.size - list.size + 0.5) / (list.size + 0.5))
            for (p in list) {
                if (!accept(passages[p.passage])) continue
                val norm = K1 * (1 - B + B * lengths[p.passage] / averageLength)
                scores.merge(p.passage, idf * p.weight * (K1 + 1) / (p.weight + norm), Double::plus)
                matched.merge(p.passage, 1, Int::plus)
            }
        }
        val asked = terms.toSet().size.coerceAtLeast(1)
        return scores.map { (i, score) ->
            // Two different words of the question beat the same word twice.
            Hit(passages[i], score * (0.6 + 0.4 * matched.getValue(i) / asked))
        }.sortedByDescending { it.score }
    }

    /** Where a word was said, or another one that means the same. */
    private fun where(term: String): List<Posting>? {
        val same = SameThing.meantBy(term).flatMap { postings[it].orEmpty() }
        val own = postings[term] ?: if (same.isEmpty()) similar(term) else null
        return if (same.isEmpty()) own else join(own.orEmpty() + same.map { Posting(it.passage, it.weight * 0.8f) })
    }

    /** For a word that never occurs: the words that start alike (compounds, mishearings). */
    private fun similar(term: String): List<Posting>? {
        if (term.length < 5) return null
        val prefix = term.take(maxOf(5, term.length - 2))
        val found = postings.entries.filter { it.key.startsWith(prefix) }.flatMap { it.value }
        if (found.isEmpty()) return null
        return join(found.map { Posting(it.passage, it.weight * 0.6f) })
    }

    private fun join(found: List<Posting>): List<Posting> =
        found.groupBy { it.passage }.map { (passage, list) -> Posting(passage, list.sumOf { it.weight.toDouble() }.toFloat()) }

    companion object {
        private const val K1 = 1.2f
        private const val B = 0.6f

        /** About what is said in half a minute. */
        private const val WORDS_PER_PASSAGE = 70
        private const val LONG_PAUSE_MS = 20_000

        /** Search keys of a text, without the words that carry no meaning. */
        fun terms(text: String): List<String> =
            Phonetics.words(text).filter { it.length > 1 && it !in StopWords }.map(Phonetics::stem)

        private fun split(lines: List<MemoryLine>): List<Passage> {
            val out = ArrayList<Passage>()
            var current = ArrayList<MemoryLine>()
            var words = 0
            for (line in lines) {
                val last = current.lastOrNull()
                val newSubject = last != null &&
                    (last.dialogueId != line.dialogueId || line.startMs - last.endMs > LONG_PAUSE_MS || words >= WORDS_PER_PASSAGE)
                if (newSubject) {
                    out += Passage(current)
                    current = ArrayList()
                    words = 0
                }
                current += line
                words += line.text.count { it == ' ' } + 1
            }
            if (current.isNotEmpty()) out += Passage(current)
            return out
        }
    }
}

package com.whisperlm.app.memory

import com.whisperlm.app.core.text.Phonetics
import com.whisperlm.app.core.text.StopWords
import com.whisperlm.app.domain.Source
import java.time.LocalDate
import kotlin.math.exp

/** Lines in a row that go into the prompt, and that the answer can point to. */
data class Excerpt(val lines: List<MemoryLine>, val score: Double) {
    val dialogueId: Long get() = lines.first().dialogueId
    val title: String get() = lines.first().title
    val recordedAt: Long get() = lines.first().recordedAt
    val startMs: Long get() = lines.first().startMs

    fun source() = Source(dialogueId, startMs, title, recordedAt)
}

data class Recalled(
    val excerpts: List<Excerpt>,
    /** False for «γεια σου»: the question does not ask about any conversation. */
    val searched: Boolean,
)

/** Chooses what the model gets to read before it answers a question. */
class Recall(private val index: MemoryIndex, lines: List<MemoryLine>, private val names: Map<Long, String>) {

    private val byDialogue: Map<Long, List<MemoryLine>> = lines.groupBy { it.dialogueId }
    private val nameStems: Map<String, Set<Long>> = HashMap<String, MutableSet<Long>>().apply {
        for ((id, name) in names) {
            for (word in Phonetics.words(name)) if (word.length > 2) getOrPut(Phonetics.stem(word)) { HashSet() } += id
        }
    }

    /**
     * @param previous the question before this one; «και τι ώρα;» only makes sense with it
     * @param limit how many excerpts at most
     */
    fun recall(question: String, previous: String? = null, limit: Int = 6, today: LocalDate = LocalDate.now()): Recalled {
        if (index.isEmpty) return Recalled(emptyList(), searched = false)
        var query = Query(question, today)
        if (query.isVague && previous != null) query = query.continued(Query(previous, today))
        if (query.isEmpty) return Recalled(emptyList(), searched = false)

        val inTime: (Passage) -> Boolean = { p -> query.days?.contains(p.saidAt) ?: true }
        var hits = index.search(query.terms, inTime)
        // «Τι είπαμε χθες για τη δουλειά;» when nothing was said about work yesterday: maybe it was another day.
        if (hits.isEmpty() && query.terms.isNotEmpty() && query.days != null) hits = index.search(query.terms)

        if (hits.isEmpty() && (query.people.isNotEmpty() || query.days != null) && query.subject.isEmpty()) {
            return Recalled(overview(query, inTime, limit), searched = true)
        }

        val now = System.currentTimeMillis()
        val ranked = hits.map { hit ->
            var score = hit.score
            if (query.people.isNotEmpty() && hit.passage.people.any { it in query.people }) score *= 1.6
            val ageDays = ((now - hit.passage.recordedAt) / 86_400_000.0).coerceAtLeast(0.0)
            score *= 1 + 0.15 * exp(-ageDays / 30)
            Hit(hit.passage, score)
        }.sortedByDescending { it.score }
        val best = ranked.firstOrNull()?.score ?: 0.0
        // Weak matches only distract a small model.
        return Recalled(merge(ranked.filter { it.score >= best * 0.35 }.take(limit)), searched = true)
    }

    /** One conversation: all of it, or passages from its whole length when it is too long to read. */
    fun sample(dialogueId: Long, maxChars: Int, length: (Excerpt) -> Int): List<Excerpt> {
        val all = byDialogue[dialogueId] ?: return emptyList()
        val whole = Excerpt(all, 1.0)
        if (length(whole) <= maxChars) return listOf(whole)
        val parts = index.passages.filter { it.dialogueId == dialogueId }.map { Excerpt(it.lines, 1.0) }
        val average = parts.sumOf(length) / parts.size.coerceAtLeast(1)
        var count = (maxChars / average.coerceAtLeast(1)).coerceIn(1, parts.size)
        while (true) {
            // The beginning and the end say most about a conversation, so both are always there.
            val chosen = if (count == 1) listOf(parts.first()) else (0 until count).map { parts[it * (parts.size - 1) / (count - 1)] }.distinct()
            if (count == 1 || chosen.sumOf(length) <= maxChars) return chosen
            count--
        }
    }

    /** No subject, only a time or a person: a sample of everything that fits, spread over the conversations. */
    private fun overview(query: Query, inTime: (Passage) -> Boolean, limit: Int): List<Excerpt> {
        val fitting = index.passages.filter { p ->
            inTime(p) && (query.people.isEmpty() || p.people.any { it in query.people })
        }
        if (fitting.isEmpty()) return emptyList()
        // Without a date the newest conversations matter most.
        val pool = if (query.days == null) fitting.takeLast(limit * 3) else fitting
        val step = maxOf(1.0, pool.size.toDouble() / limit)
        return (0 until minOf(limit, pool.size)).map { Excerpt(pool[(it * step).toInt()].lines, 1.0) }
    }

    /** Adds a line or two of context around every hit and joins what overlaps. */
    private fun merge(hits: List<Hit>): List<Excerpt> {
        class Range(val dialogue: Long, var from: Int, var to: Int, val score: Double)
        val ranges = ArrayList<Range>()
        for (hit in hits) {
            val all = byDialogue.getValue(hit.passage.dialogueId)
            val first = all.indexOf(hit.passage.lines.first())
            val from = (first - 1).coerceAtLeast(0)
            val to = (first + hit.passage.lines.size - 1 + 2).coerceAtMost(all.lastIndex)
            val overlapping = ranges.firstOrNull { it.dialogue == hit.passage.dialogueId && from <= it.to + 1 && to >= it.from - 1 }
            if (overlapping != null) {
                overlapping.from = minOf(overlapping.from, from)
                overlapping.to = maxOf(overlapping.to, to)
            } else {
                ranges += Range(hit.passage.dialogueId, from, to, hit.score)
            }
        }
        return ranges.map { Excerpt(byDialogue.getValue(it.dialogue).subList(it.from, it.to + 1), it.score) }
    }

    private inner class Query(
        val subject: List<String>,
        val people: Set<Long>,
        val nameTerms: List<String>,
        val days: TimeExpressions.Days?,
        val words: Int,
    ) {
        constructor(question: String, today: LocalDate, time: TimeExpressions.Found? = TimeExpressions.find(question, today)) : this(
            words = Phonetics.words(question),
            time = time,
        )

        private constructor(words: List<String>, time: TimeExpressions.Found?) : this(
            subject = words.filter { it.length > 1 && it !in StopWords && time?.words?.contains(it) != true }
                .map(Phonetics::stem).filter { it !in nameStems && it !in ABOUT_TALKING },
            people = words.flatMapTo(HashSet()) { w -> nameStems[Phonetics.stem(w)].orEmpty() },
            nameTerms = words.map(Phonetics::stem).filter { it in nameStems },
            days = time?.days,
            words = words.size,
        )

        /** Names count as search words too: others may have talked about the person. */
        val terms: List<String> get() = if (subject.isEmpty() && people.isNotEmpty()) emptyList() else subject + nameTerms
        val isEmpty: Boolean get() = subject.isEmpty() && people.isEmpty() && days == null

        /** «και τι ώρα;», «γιατί;»: a question that leans on the one before. */
        val isVague: Boolean get() = subject.size <= 1 && people.isEmpty() && words <= 6

        fun continued(before: Query) = Query(
            subject + before.subject, before.people + people, before.nameTerms + nameTerms, days ?: before.days, words + before.words,
        )
    }

    private companion object {
        /** «τι συζήτηση κάναμε», «κάνε μου περίληψη»: about conversations in general. */
        val ABOUT_TALKING: Set<String> = listOf(
            "συζήτηση", "συνομιλία", "συνομιλίες", "κουβέντα", "διάλογος", "διάλογο", "ηχογράφηση", "κάναμε", "έκανα", "κάνε", "γίνει", "έγινε",
            "περίληψη", "σύνοψη", "conversation", "conversations", "summary", "summarize", "recording", "δώσε", "βρες", "δείξε",
        ).mapTo(HashSet(), Phonetics::stem)
    }
}

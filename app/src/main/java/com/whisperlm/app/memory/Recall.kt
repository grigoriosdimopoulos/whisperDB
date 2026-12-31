package com.whisperlm.app.memory

import com.whisperlm.app.core.text.Phonetics
import com.whisperlm.app.core.text.StopWords
import com.whisperlm.app.domain.Source
import java.time.LocalDate
import java.util.Collections
import kotlin.math.exp

/** Lines in a row that go into the prompt, and that the answer can point to. */
data class Excerpt(val lines: List<MemoryLine>, val score: Double) {
    val dialogueId: Long get() = lines.first().dialogueId
    val title: String get() = lines.first().title
    val recordedAt: Long get() = lines.first().recordedAt
    val startMs: Long get() = lines.first().startMs

    fun source() = Source(dialogueId, startMs, title, recordedAt)
}

/** What somebody wants to hear. */
enum class Wish {
    /** The answer to a question about something that was said. */
    Answer,

    /** What one conversation was about. */
    Summary,

    /** A little about everything: what was said on a day, by a person, or lately. */
    Overview,

    /** Small talk. Nothing is looked for. */
    Chat,
}

/**
 * What the memory finds for a question.
 *
 * @property about the one conversation that is meant, if one is
 * @property free it can be done without knowing what was said: «γράψε μου ένα ποίημα», «πώς φτιάχνω μακαρόνια;»
 * @property after the earlier question that this one goes on from: «Πότε είναι το ραντεβού;», when it is «Και πού;»
 */
class Recalled(
    val wish: Wish,
    val about: Long? = null,
    val free: Boolean = false,
    val after: String? = null,
    private val choose: (maxChars: Int, length: (Excerpt) -> Int) -> List<Excerpt> = { _, _ -> emptyList() },
) {
    /** Where the answer will come from, before anybody knows how much the model can read. */
    val excerpts: List<Excerpt> by lazy { within(GLANCE) { it.lines.sumOf { line -> line.text.length } } }

    /** What fits into [maxChars], counted by [length]. */
    fun within(maxChars: Int, length: (Excerpt) -> Int): List<Excerpt> = choose(maxChars, length)

    private companion object {
        const val GLANCE = 1_600
    }
}

/** Chooses what the model gets to read before it answers a question. */
class Recall(private val index: MemoryIndex, private val lines: List<MemoryLine>, private val names: Map<Long, String>) {

    /** One conversation, and how somebody may call it. */
    private class Conversation(val lines: List<MemoryLine>) {
        val id: Long get() = lines.first().dialogueId
        val recordedAt: Long get() = lines.first().recordedAt
        val title: List<String> = Phonetics.words(lines.first().title).map(Phonetics::plain)
        val titleStems: Set<String> = title.mapTo(HashSet(), Phonetics::stem)
        val people: Set<Long> = lines.mapNotNullTo(HashSet()) { it.personId }
    }

    private val byDialogue: Map<Long, List<MemoryLine>> = lines.groupBy { it.dialogueId }
    private val passages: Map<Long, List<Passage>> = index.passages.groupBy { it.dialogueId }
    private val newestFirst: List<Conversation> = byDialogue.values.map(::Conversation).sortedByDescending { it.recordedAt }
    private val nameStems: Map<String, Set<Long>> = HashMap<String, MutableSet<Long>>().apply {
        for ((id, name) in names) {
            for (word in Phonetics.words(name)) if (word.length > 2) getOrPut(Phonetics.stem(word)) { HashSet() } += id
        }
    }

    /** Whether this was made of the same lines and names. */
    fun knows(lines: List<MemoryLine>, names: Map<Long, String>): Boolean = this.lines == lines && this.names == names

    /**
     * @param earlier the questions before this one, the latest one last; «και τι ώρα;» only makes sense with them
     * @param before the conversation that was talked about until now, if it was one
     * @param limit how many excerpts at most
     */
    fun recall(question: String, earlier: List<String> = emptyList(), before: Long? = null, limit: Int = 6, today: LocalDate = LocalDate.now()): Recalled {
        var query = understand(question, today)
        // «Και πού;», «και με ποιον;»: neither says what it is about, only the question before both does.
        val clear = earlier.takeLast(FAR).asReversed().firstOrNull { !understand(it, today).saysNothing }
        val last = clear?.let { understand(it, today) }
        val until = before?.takeIf { it in byDialogue } ?: last?.let { about(it, null) }

        about(query, until)?.let { id ->
            val subject = query.subject.filter { it !in newestFirst.first { c -> c.id == id }.titleStems }
            return if (subject.isEmpty() && query.general) whole(id) else inside(id, subject, query.nameTerms, limit)
        }
        val after = clear.takeIf { query.leans && last?.titled == null && last?.one == false }
        // After a summary the next question is about the same conversation, as long as that has something to say to it.
        if (until != null && query.days == null && query.people.isEmpty() && !query.talks) {
            if (query.leans || index.search(query.subject) { it.dialogueId == until }.isNotEmpty()) return inside(until, query.subject, emptyList(), limit, after)
        }
        if (query.leans && last != null) query = query.continued(last)

        if (query.subject.isEmpty()) return if (query.people.isNotEmpty() || query.days != null || query.talks) survey(query, after) else Recalled(Wish.Chat)

        var hits = index.search(query.terms, query.nameTerms) { p -> query.days?.contains(p.saidAt) ?: true }
        // «Τι είπαμε χθες για τη δουλειά;» when nothing was said about work yesterday: maybe it was another day.
        if (hits.isEmpty() && query.days != null) hits = index.search(query.terms, query.nameTerms)
        return Recalled(Wish.Answer, free = query.free, after = after) { maxChars, length -> merge(best(hits, query.people).take(limit)).fit(maxChars, length) }
    }

    /** A second look, when the search has led nowhere: at what was said last and has not been [read] yet. Most questions are about that, only in other words. */
    fun latest(read: List<Excerpt>): Recalled {
        val seen = read.mapTo(HashSet()) { it.dialogueId }
        return Recalled(Wish.Answer) { maxChars, length ->
            var left = maxChars
            newestFirst.filter { it.id !in seen }.take(LATELY)
                .flatMap { c -> if (left < LEAST) emptyList() else sample(c.id, left, length).also { left -= it.sumOf(length) } }
                .sortedWith(inTime)
        }
    }

    /** One conversation and nothing else. */
    fun whole(dialogueId: Long): Recalled = Recalled(Wish.Summary, dialogueId) { maxChars, length -> sample(dialogueId, maxChars, length) }

    /** One conversation: all of it, or passages from its whole length when it is too long to read. */
    fun sample(dialogueId: Long, maxChars: Int, length: (Excerpt) -> Int): List<Excerpt> =
        sample(dialogueId, passages[dialogueId].orEmpty(), maxChars, length)

    /** One conversation from beginning to end, in parts that can be read one after the other. */
    fun parts(dialogueId: Long, maxChars: Int, length: (Excerpt) -> Int): List<Excerpt> {
        val out = ArrayList<Excerpt>()
        for (passage in passages[dialogueId].orEmpty()) {
            val longer = out.lastOrNull()?.let { it.copy(lines = it.lines + passage.lines) }
            if (longer != null && length(longer) <= maxChars) out[out.lastIndex] = longer else out += Excerpt(passage.lines, 1.0)
        }
        return out
    }

    /** A question about something in one conversation. If that is short, it is read as a whole: then nothing can be overlooked. */
    private fun inside(id: Long, subject: List<String>, names: List<String>, limit: Int, after: String? = null) = Recalled(Wish.Answer, id, after = after) { maxChars, length ->
        val whole = Excerpt(byDialogue.getValue(id), 1.0)
        if (length(whole) <= maxChars) return@Recalled listOf(whole)
        val hits = index.search(subject + names, names) { it.dialogueId == id }
        if (hits.isEmpty()) sample(id, maxChars, length) else merge(best(hits, emptySet()).take(limit)).fit(maxChars, length)
    }

    /** Hits in the order in which they help. Weak ones only distract a small model. */
    private fun best(hits: List<Hit>, people: Set<Long>): List<Hit> {
        val now = System.currentTimeMillis()
        val ranked = hits.map { hit ->
            var score = hit.score
            if (people.isNotEmpty() && hit.passage.people.any { it in people }) score *= 1.6
            val ageDays = ((now - hit.passage.recordedAt) / 86_400_000.0).coerceAtLeast(0.0)
            score *= 1 + 0.15 * exp(-ageDays / 30)
            Hit(hit.passage, score)
        }.sortedByDescending { it.score }
        val best = ranked.firstOrNull()?.score ?: 0.0
        return ranked.filter { it.score >= best * 0.35 }
    }

    private fun sample(id: Long, parts: List<Passage>, maxChars: Int, length: (Excerpt) -> Int): List<Excerpt> {
        val whole = Excerpt(byDialogue[id] ?: return emptyList(), 1.0)
        if (length(whole) <= maxChars) return listOf(whole)
        val pieces = parts.map { Excerpt(it.lines, 1.0) }
        if (pieces.isEmpty()) return emptyList()
        val average = pieces.sumOf(length) / pieces.size
        var count = (maxChars / average.coerceAtLeast(1)).coerceIn(1, pieces.size)
        while (true) {
            // The beginning and the end say most about a conversation, so both are always there.
            val chosen = if (count == 1) listOf(pieces.first()) else (0 until count).map { pieces[it * (pieces.size - 1) / (count - 1)] }.distinct()
            if (count == 1 || chosen.sumOf(length) <= maxChars) return chosen
            count--
        }
    }

    /** No subject, only a time or a person, or not even that: a little of every conversation that fits, the latest ones first. */
    private fun survey(query: Query, after: String?): Recalled {
        val pool = newestFirst.mapNotNull { conversation ->
            val fitting = passages[conversation.id].orEmpty().filter { p ->
                (query.days?.contains(p.saidAt) ?: true) && (query.people.isEmpty() || p.people.any { it in query.people })
            }
            fitting.ifEmpty { null }?.let { conversation.id to it }
        }.take(if (query.days == null) LATELY else MOST)
        // «Με ποιον μίλησα χθες;» wants to know one thing, and not how the day went.
        return Recalled(if (query.general) Wish.Overview else Wish.Answer, after = after) { maxChars, length ->
            val size = pool.associate { (id, _) -> id to length(Excerpt(byDialogue.getValue(id), 1.0)) }
            // The short ones first: what they leave over goes to the long ones.
            val some = pool.take((maxChars / LEAST).coerceAtLeast(1)).sortedBy { (id, _) -> size.getValue(id) }
            var left = maxChars
            some.flatMapIndexed { i, (id, fitting) -> sample(id, fitting, left / (some.size - i), length).also { left -= it.sumOf(length) } }
                .sortedWith(inTime)
        }
    }

    /** The one conversation that a question means: by its title, or as «η τελευταία συνομιλία». [before] is the one that was talked about. */
    private fun about(query: Query, before: Long?): Long? {
        query.titled?.let { return it }
        if (!query.one) return null
        val pool = newestFirst.filter { c ->
            (query.days == null || c.lines.any { query.days.contains(c.recordedAt + it.startMs) }) && (query.people.isEmpty() || c.people.any { it in query.people })
        }
        return when (query.which) {
            Which.Last -> pool.firstOrNull()
            Which.BeforeLast -> pool.getOrNull(1)
            // «και η προηγούμενη;» is the one before that which was talked about.
            Which.Previous -> pool.firstOrNull { c -> before == null || c.recordedAt < byDialogue.getValue(before).first().recordedAt }
            null -> if (query.subject.isEmpty()) pool.firstOrNull() else pool.firstOrNull { c -> query.subject.all { it in c.titleStems } }
        }?.id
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

    private enum class Which { Last, BeforeLast, Previous }

    /** What was understood of a question. */
    private class Query(
        val subject: List<String>,
        val people: Set<Long>,
        val nameTerms: List<String>,
        val days: TimeExpressions.Days?,
        /** The conversation whose title stands in the question. */
        val titled: Long? = null,
        /** It speaks of one conversation: «στη συνομιλία», «την τελευταία ηχογράφηση». */
        val one: Boolean = false,
        val which: Which? = null,
        /** «Τι είπαμε;», «ποια θέματα συζητήσαμε;»: it is about what was said in general. */
        val talks: Boolean = false,
        /** It wants to know what was said, and not when, where or by whom. */
        val general: Boolean = true,
        /** «Και πού;», «και ο Κώστας;», «τι ώρα θα έρθει;»: it goes on from the question before it. */
        val leans: Boolean = false,
        /** Something is to be made or explained, and not remembered. */
        val free: Boolean = false,
    ) {
        /** Names count as search words too: others may have talked about the person. */
        val terms: List<String> get() = subject + nameTerms

        /** Nobody could tell what it is about. */
        val saysNothing: Boolean get() = terms.isEmpty() && days == null && titled == null && !one && !talks

        fun continued(before: Query) = Query(
            subject + before.subject, people.ifEmpty { before.people }, nameTerms.ifEmpty { before.nameTerms }, days ?: before.days,
            talks = before.talks, general = general && before.general,
        )
    }

    private fun understand(question: String, today: LocalDate): Query {
        val all = Phonetics.words(question)
        val plain = all.map(Phonetics::plain)
        val quoted = '«' in question || '"' in question
        val named = newestFirst.filter { it.title.size > 1 || quoted && it.title.isNotEmpty() }.sortedByDescending { it.title.size }
            .firstNotNullOfOrNull { c -> Collections.indexOfSubList(plain, c.title).takeIf { it >= 0 }?.let { c to it } }
        // «Πέμπτη» in the title of a conversation is not the day that somebody asks about.
        val words = if (named == null) all else all.filterIndexed { i, _ -> i !in named.second until named.second + named.first.title.size }
        val time = TimeExpressions.find(words.joinToString(" "), today)
        val sounds = words.map(Phonetics::sound)
        val stems = words.map(Phonetics::stem)

        val conversation = sounds.indexOfFirst { it in ONE }
        val around = if (conversation < 0) emptyList() else sounds.subList((conversation - 3).coerceAtLeast(0), conversation)
        val summary = sounds.any { it in SUMMARY }
        val talks = sounds.any { it in TALKED || it in MANY }
        val about = words.indices.filter { i ->
            words[i].length > 1 && words[i] !in StopWords && time?.words?.contains(words[i]) != true && stems[i] !in nameStems && stems[i] !in ABOUT_TALKING &&
                !(sounds[i] in KINDS && i > 0 && sounds[i - 1] in WHAT)
        }
        val subject = about.map { stems[it] }
        val people = stems.flatMapTo(HashSet()) { nameStems[it].orEmpty() }
        val asks = '?' in question || ';' in question || "τι" in plain || "what" in plain || sounds.any { it in PARTICULAR }
        val leans = !talks && !summary && words.size <= SHORT && when {
            // «Και ο Κώστας;» has no question word of its own.
            plain.firstOrNull() in AND && "τι" !in plain && sounds.none { it in PARTICULAR } -> asks || about.isNotEmpty() || people.isNotEmpty()
            // «Το ξενοδοχείο» can be looked for. «Θα έρθει» and «το πήρε» need somebody who was spoken of before.
            else -> asks && people.isEmpty() && subject.size <= 1 && plain.none { it in YOU } && about.none { i -> i > 0 && sounds[i - 1] in ARTICLES && !VERB.containsMatchIn(Phonetics.plain(words[i])) }
        }
        return Query(
            subject = subject,
            people = people,
            nameTerms = stems.filter { it in nameStems },
            days = time?.days,
            titled = named?.first?.id,
            // «Μια συζήτηση» may be any, «η συζήτηση» is one. «Κάνε μου μια περίληψη» means the last one.
            one = if (conversation >= 0) summary || around.any { it in THE } else summary && subject.isEmpty() && time == null && sounds.none { it in MANY },
            which = around.firstNotNullOfOrNull { if (it in LAST) Which.Last else if (it in BEFORE_LAST) Which.BeforeLast else if (it in PREVIOUS) Which.Previous else null },
            talks = talks,
            general = summary || talks || sounds.none { it in PARTICULAR },
            leans = leans,
            free = isFree(plain, sounds) || SUM.containsMatchIn(question),
        )
    }

    /** «Γράψε μου ένα…», «μετάφρασε…», «πώς (να) φτιάχνω…»: who asks how something went does not ask in the first person. */
    private fun isFree(plain: List<String>, sounds: List<String>): Boolean {
        if (sounds.any { it in HELP }) return true
        val make = sounds.indexOfFirst { it in MAKE }
        if (make >= 0 && sounds.drop(make + 1).take(2).any { it in SOME }) return true
        val how = plain.indexOfFirst { it == "πωσ" }
        return how >= 0 && plain.drop(how + 1).firstOrNull { it !in SMALL }?.endsWith('ω') == true
    }

    private companion object {
        val inTime: Comparator<Excerpt> = compareBy({ it.recordedAt }, { it.startMs })

        /** From how many conversations at most a day is told, and what was said lately. */
        const val MOST = 10
        const val LATELY = 6

        /** A question that goes on from another one has no more words than this, and that one is not further back. */
        const val SHORT = 6
        const val FAR = 4

        /** With less than this many letters of a conversation nobody can say what it was about. */
        const val LEAST = 350

        private fun sounds(words: String): Set<String> = words.split(' ').mapTo(HashSet(), Phonetics::sound)

        val ONE = sounds("συνομιλία συνομιλίας συζήτηση συζήτησης κουβέντα κουβέντας ηχογράφηση ηχογράφησης διάλογος διάλογο διαλόγου conversation recording discussion")
        val MANY = sounds("συνομιλίες συνομιλιών συζητήσεις συζητήσεων κουβέντες ηχογραφήσεις ηχογραφήσεων διάλογοι διαλόγους conversations recordings θέματα θεμάτων topics")
        val THE = sounds("η τη την της στη στην αυτή αυτήν αυτής εκείνη εκείνης ο τον του στον the this that")
        val LAST = sounds("τελευταία τελευταίας τελευταίο τελευταίου πρόσφατη πρόσφατης last latest")
        val BEFORE_LAST = sounds("προτελευταία προτελευταίας προτελευταίο")
        val PREVIOUS = sounds("προηγούμενη προηγούμενης προηγούμενο previous")
        val SUMMARY = sounds("σύνοψη σύνοψης περίληψη περίληψης συνόψισε συνόψισέ summary summarize recap")
        val TALKED = sounds("είπαμε λέγαμε είπα έλεγα συζητήσαμε συζητούσαμε μιλήσαμε μιλούσαμε κουβεντιάσαμε αναφέραμε συμφωνήσαμε αποφασίσαμε κανονίσαμε θυμάσαι talked discussed agreed decided")
        val PARTICULAR = sounds("ποιος ποια ποιο ποιον ποιοι ποιους ποιες πόσο πόση πόσα πόσοι πόσες πού πότε πώς γιατί who which when where why how")

        /** «Τι ώρα» and «ποια μέρα» are other words for «πότε», and nothing to look for. */
        val WHAT = sounds("τι ποια ποιο ποιον ποιες what which")
        val KINDS = sounds("ώρα ώρες μέρα μέρες ημέρα ημερομηνία λόγο τρόπο μέρος σημείο time day date")

        val AND = setOf("και", "κι", "and")
        val ARTICLES = sounds("ο η το οι τα τον την τη του της των τους τις στο στη στην στον στα στους στις the")
        val VERB = Regex("(ει|εισ|ουν|ουνε|ουμε|αμε|ω|ται|ε)$")

        /** «Τι κάνεις;», «ποια είσαι;»: that is about nobody else. */
        val YOU = setOf("εισαι", "κανεισ")

        val HELP = sounds("μετάφρασε μετέφρασε υπολόγισε διόρθωσε εξήγησε εξήγησέ βοήθησε βοήθησέ βοήθα translate explain calculate")
        val MAKE = sounds("γράψε φτιάξε πες δώσε κάνε πρότεινε πρότεινέ σκέψου write tell give make suggest")
        val SOME = sounds("ένα έναν μια μία κάτι μερικά μερικές λίγα λίγες δύο τρία τρεις πέντε δέκα ιδέες a an some something")
        val SMALL = setOf("να", "θα", "μπορω", "το", "τα", "τη", "την", "τον", "τουσ", "τισ", "μια", "ενα", "εναν")

        /** «Πόσο κάνει 17 επί 23;» */
        val SUM = Regex("""\d\s*(επί|συν|μείον|δια|διά|[-+*/x×÷:]|%|τοις εκατό)\s*(του\s*)?\d""", RegexOption.IGNORE_CASE)

        /** «τι συζήτηση κάναμε», «κάνε μου περίληψη», «τι είπε τελευταία»: about conversations in general, and not what they were about. */
        val ABOUT_TALKING: Set<String> = (
            "συζήτηση συνομιλία συνομιλίες κουβέντα διάλογος διάλογο ηχογράφηση κάναμε έκανα κάνε κάνουμε γίνει έγινε " +
                "περίληψη σύνοψη συνόψισε σύντομη σύντομα αναλυτική μικρή δώσε βρες δείξε γράψε " +
                "θέμα θέματα αναφέραμε συμφωνήσαμε αποφασίσαμε κανονίσαμε κουβεντιάσαμε συζητούσαμε μιλούσαμε " +
                "τελευταία τελευταίο τελευταίες πρόσφατα πρόσφατη πρόσφατες προτελευταία προηγούμενη προηγούμενο " +
                "conversation conversations summary summarize recap recording recordings discussion topics last latest lately recently previous"
            ).split(' ').mapTo(HashSet(), Phonetics::stem)
    }
}

/** Takes excerpts in order of relevance until the space is used up; the last one may be cut. */
internal fun List<Excerpt>.fit(maxChars: Int, length: (Excerpt) -> Int): List<Excerpt> {
    val out = ArrayList<Excerpt>()
    var left = maxChars
    for (excerpt in this) {
        var candidate = excerpt
        while (candidate.lines.size > 1 && length(candidate) > left) candidate = candidate.copy(lines = candidate.lines.dropLast(1))
        val size = length(candidate)
        if (size > left && out.isNotEmpty()) break
        out += candidate
        left -= size
        if (left < 150) break
    }
    return out
}

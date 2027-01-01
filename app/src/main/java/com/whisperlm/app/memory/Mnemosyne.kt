package com.whisperlm.app.memory

import com.whisperlm.app.core.Wakefulness
import com.whisperlm.app.core.di.AppScope
import com.whisperlm.app.core.inWords
import com.whisperlm.app.data.ChatRepository
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.data.PeopleRepository
import com.whisperlm.app.domain.ChatMessage
import com.whisperlm.app.domain.ChatRole
import com.whisperlm.app.domain.Source
import com.whisperlm.app.ml.llm.LlmEvent
import com.whisperlm.app.ml.llm.LlmMessage
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.llm.LlmStats
import com.whisperlm.app.ml.llm.Mind
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is going on between a question and its answer. */
data class Thinking(
    val phase: Phase = Phase.Searching,
    /** Progress within the phase, or null when it cannot be known. */
    val fraction: Float? = null,
    val sources: List<Source> = emptyList(),
    val text: String = "",
    val startedAt: Long = System.currentTimeMillis(),
    /** Which part of a long conversation is being read, and of how many. */
    val part: Int = 1,
    val parts: Int = 1,
    /** Who is at work when several minds think together, and as which of how many. */
    val mind: String? = null,
    val turn: Int = 1,
    val minds: Int = 1,
    /** What each of them has answered so far. */
    val drafts: List<Draft> = emptyList(),
    /** Whether the last one is choosing among the answers of all of them. */
    val deciding: Boolean = false,
) {
    enum class Phase { Searching, Waking, Tuning, Reading, Speaking }

    data class Draft(val mind: String, val text: String)
}

/** Who has thought about the last question, where several are chosen to think together, and who of them [wrote] what was answered. */
data class Council(val minds: List<String>, val wrote: List<String>)

/**
 * Answers questions about the conversations: searches them, gives the best
 * excerpts to the language model and passes on what it says. Where several models
 * think together, each answers for itself, and the one in use has the last word.
 * Lives outside the screens, so an answer continues while the person looks at
 * something else.
 */
@Singleton
class Mnemosyne @Inject constructor(
    @AppScope private val scope: CoroutineScope,
    dialogues: DialogueRepository,
    private val people: PeopleRepository,
    private val chat: ChatRepository,
    private val models: ModelStore,
    private val llm: Mind,
    private val wakefulness: Wakefulness,
) {
    private val keeper = Keeper(dialogues.memory, people.people.map { persons -> persons.associate { it.id to it.name } })

    val messages: Flow<List<ChatMessage>> = chat.messages

    private val _thinking = MutableStateFlow<Thinking?>(null)
    val thinking: StateFlow<Thinking?> = _thinking

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** How the last answer went, for those who want to know. */
    private val _lastStats = MutableStateFlow<LlmStats?>(null)
    val lastStats: StateFlow<LlmStats?> = _lastStats

    private val _council = MutableStateFlow<Council?>(null)
    val council: StateFlow<Council?> = _council

    private var job: Job? = null

    /** Which conversation a question was about, and whether about all of it: for when it is asked again, and for the one that comes after it. */
    private class About(val dialogueId: Long, val whole: Boolean)
    private val abouts = ConcurrentHashMap<String, About>()

    /** Loads the model that will speak first and lets it read the fixed part of the prompt while the person is still typing. */
    fun prepare() {
        scope.launch {
            if (_thinking.value != null) return@launch
            val first = minds().firstOrNull() ?: return@launch
            if (llm.wakeUp(who = first.unlessInUse) && _thinking.value == null) {
                llm.warmUp(listOf(prompt().system))
            }
        }
    }

    fun ask(question: String) {
        val text = question.trim()
        if (text.isEmpty() || _thinking.value != null) return
        _error.value = null
        _thinking.value = Thinking()
        job = scope.launch {
            val history = chat.messages.first()
            chat.addQuestion(text)
            answer(text, history)
        }
    }

    /** Answers from one conversation only, for example with a summary of it. */
    fun askAbout(dialogueId: Long, question: String) {
        if (_thinking.value != null) return
        _error.value = null
        _thinking.value = Thinking()
        job = scope.launch {
            chat.addQuestion(question)
            answer(question, emptyList(), dialogueId)
        }
    }

    /** Answers the last question once more. */
    fun again() {
        if (_thinking.value != null) return
        _error.value = null
        _thinking.value = Thinking()
        job = scope.launch {
            val all = chat.messages.first()
            val question = all.lastOrNull { it.role == ChatRole.User }
            if (question == null) {
                _thinking.value = null
                return@launch
            }
            val before = all.firstOrNull { it.id > question.id }
            before?.let { chat.deleteFrom(it.id) }
            answer(question.text, all.takeWhile { it.id < question.id }, abouts[question.text]?.takeIf { it.whole }?.dialogueId)
        }
    }

    /** Stops speaking. What has been said so far is kept. */
    fun stop() {
        llm.stop()
        if (_thinking.value?.text.isNullOrEmpty()) job?.cancel()
    }

    fun clear() {
        val running = job
        running?.cancel()
        llm.stop()
        _error.value = null
        abouts.clear()
        scope.launch {
            // An answer that is stopped leaves what it has said so far. That is to be forgotten, too.
            running?.join()
            chat.clear()
        }
    }

    fun dismissError() {
        _error.value = null
    }

    /** What the reader sees of an answer, and where it comes from. Until the last one speaks, it is what the one [before] it has answered. */
    private class Reply(var text: String = "", var sources: List<Source> = emptyList(), var before: Reply? = null) {
        /** Who wrote it, when that is not the one in use. */
        val wrote = LinkedHashSet<String>()
    }

    /** @param about the only conversation the answer may come from */
    private suspend fun answer(question: String, history: List<ChatMessage>, about: Long? = null) {
        val reply = Reply()
        val awake = wakefulness.hold("answer")
        var council: Council? = null
        _council.value = null
        try {
            val recall = keeper.recall()
            val earlier = history.filter { it.role == ChatRole.User }.map { it.text }
            val recalled = withContext(Dispatchers.Default) {
                if (about != null) recall.whole(about) else recall.recall(question, earlier, earlier.lastOrNull()?.let { abouts[it] }?.dialogueId)
            }
            recalled.about?.let { abouts[question] = About(it, recalled.wish == Wish.Summary) }

            val minds = minds()
            if (minds.isEmpty()) {
                quote(recalled)
                return
            }
            val before = history.takeLast(6)
            // Small talk and recipes are not worth it that several minds wake up.
            val together = minds.size > 1 && recalled.wish != Wish.Chat && !recalled.free
            val first = Recommended.title(minds.last())
            // Whoever has chosen several is told when only one of them answers.
            if (minds.size > 1 && !together) show { it.copy(mind = first) }
            val company = if (together) consult(minds, question, recall, recalled, before, reply) else Company()
            val others = company.said
            if (minds.size > 1) council = Council(company.minds + first, listOf(first))
            if (!wakeUp()) {
                _error.value = (llm.state.value as? LlmState.Failed)?.reason ?: "Το μοντέλο συνομιλίας δεν άνοιξε."
                return
            }

            // The mind may still be reading its instructions; what was found can be shown already.
            show { it.copy(phase = Thinking.Phase.Reading, fraction = null, sources = recalled.excerpts.map { found -> found.source() }) }
            val reader = reader(before)
            when (recalled.wish) {
                Wish.Chat -> speak(reader.with(reader.prompt.chat(question)), reply)
                Wish.Summary -> sumUp(question, recall, recalled, reader, reply, others)
                Wish.Overview -> {
                    val theirs = others.firstOrNull().orEmpty()
                    val (excerpts, messages) = reader.survey(question, recalled, theirs.texts())
                    if (excerpts.isEmpty()) reply.text = "${PromptBuilder.IGNORANCE}." else decide(messages, theirs, reply, excerpts) { reader.prompt.overview(question, excerpts, it) }
                }
                Wish.Answer -> lookUp(question, recall, recalled, reader, reply, others.firstOrNull().orEmpty())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _error.value = e.inWords("Κάτι πήγε στραβά.")
        } finally {
            withContext(NonCancellable) {
                val last = if (reply.text.isBlank()) reply.before ?: reply else reply
                val text = last.text.trim()
                if (text.isNotEmpty()) chat.addAnswer(text, if (PromptBuilder.admitsIgnorance(text)) emptyList() else last.sources.take(MAX_SOURCES))
                if (text.isNotEmpty()) _council.value = council?.let { it.copy(wrote = last.wrote.toList().ifEmpty { it.wrote }) }
                _thinking.value = null
            }
            awake.close()
        }
    }

    /** [who] is to be awake, or the one in use. */
    private suspend fun wakeUp(who: File? = null): Boolean {
        val watcher = scope.launch {
            llm.state.collect { state ->
                when (state) {
                    is LlmState.Waking -> show { it.copy(phase = Thinking.Phase.Waking, fraction = state.progress) }
                    is LlmState.Tuning -> show { it.copy(phase = Thinking.Phase.Tuning, fraction = null) }
                    else -> Unit
                }
            }
        }
        return try {
            llm.wakeUp(urgent = true, who = who)
        } finally {
            watcher.cancel()
        }
    }

    /** Nobody needs to name the one in use. */
    private val ModelFile.unlessInUse: File? get() = file.takeUnless { active }

    /**
     * The minds that think about the next question: those that think along, and last the one in use. One with which the app
     * has come to a bad end again and again does not think along any more.
     */
    private suspend fun minds(): List<ModelFile> {
        val all = models.minds()
        val lost = llm.hopeless()?.let { name -> all.firstOrNull { !it.active && it.name == name } } ?: return all
        models.thinkAlong(lost.name, false)
        _error.value = "Όσο σκεφτόταν το «${Recommended.title(lost)}», η εφαρμογή έκλεισε απότομα. Μάλλον δεν του φτάνει η μνήμη του κινητού, γι' αυτό δεν σκέφτεται πια μαζί με τα άλλα."
        return all - lost
    }

    /** What those have [said] who think along: all that they say of one thing together, and of a long conversation so for every part of it. [minds] are those who were awake. */
    private class Company(val said: List<List<Thinking.Draft>> = emptyList(), val minds: List<String> = emptyList())

    /**
     * What the others answer, each for itself. Only one of them fits into the memory at a time, so they come one after the
     * other, and last the one in use. Whoever does not wake up is left out.
     */
    private suspend fun consult(minds: List<ModelFile>, question: String, recall: Recall, recalled: Recalled, history: List<ChatMessage>, reply: Reply): Company {
        val parts = if (recalled.wish == Wish.Summary) prompt().let { prompt -> spread(recall.parts(recalled.about!!, SHARED_CHARS) { prompt.excerpt(it).length }, SHARED_PARTS) } else emptyList()
        val said = List(parts.size.coerceAtLeast(1)) { ArrayList<Thinking.Draft>() }
        val drafts = ArrayList<Thinking.Draft>()
        val absent = ArrayList<String>()
        minds.forEachIndexed { i, mind ->
            val name = Recommended.title(mind)
            show { it.copy(phase = Thinking.Phase.Waking, fraction = null, mind = name, turn = i + 1, minds = minds.size, drafts = drafts.toList(), part = 1, parts = 1) }
            if (mind.active) return@forEachIndexed
            if (!wakeUp(mind.file)) {
                absent += name
                return@forEachIndexed
            }
            val reader = reader(history)
            val own = Reply().apply { wrote += name }
            for (n in said.indices) {
                val (excerpts, messages) = when {
                    parts.size > 1 -> listOf(parts[n]) to listOf(reader.prompt.system, reader.prompt.part(parts[n], n + 1, parts.size, points(parts.size)))
                    recalled.wish == Wish.Summary -> reader.lay(recalled, SHARED_CHARS) { reader.prompt.summary(question, it) }
                    recalled.wish == Wish.Overview -> reader.survey(question, recalled)
                    else -> reader.search(question, recalled)
                }
                if (excerpts.isEmpty()) break
                show { it.copy(part = n + 1, parts = said.size) }
                val answer = Reply()
                val came = try {
                    speak(messages, answer, excerpts, patient = true, maxTokens = if (parts.size > 1) points(parts.size) * POINT_TOKENS else MAX_ANSWER_TOKENS, who = mind.file) { now, text ->
                        now.copy(drafts = drafts + Thinking.Draft(name, text))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Said.Stopped
                }
                if (came == Said.Stopped) {
                    absent += name
                    break
                }
                if (came == Said.Nothing) continue
                said[n] += Thinking.Draft(name, answer.text)
                own.text = below(own.text, if (parts.size > 1) heading(parts[n]) + answer.text else answer.text)
                own.sources = (if (parts.size > 1) parts.take(1) else excerpts).map { it.source() }
            }
            if (own.text.isNotEmpty()) {
                drafts += Thinking.Draft(name, own.text)
                reply.before = own
            }
        }
        if (absent.isNotEmpty()) _error.value = "${absent.joinToString(" και ") { "Το «$it»" }} δεν μπόρεσε να απαντήσει σε αυτό το κινητό. Η απάντηση βγήκε χωρίς αυτό."
        return Company(if (drafts.isEmpty()) emptyList() else said, minds.filter { !it.active }.map { Recommended.title(it) } - absent.toSet())
    }

    /** Of a very long conversation only some parts can be read in the time that somebody waits, and those come from its whole length. */
    private fun spread(parts: List<Excerpt>, most: Int): List<Excerpt> = if (parts.size <= most) parts else (0 until most).map { parts[it * (parts.size - 1) / (most - 1)] }

    /** In how many points each of so many parts is told. */
    private fun points(parts: Int): Int = (MOST_POINTS / parts).coerceIn(2, 5)

    /** Which part of a long conversation the lines below it are about. */
    private fun heading(part: Excerpt): String = "**${clock(part.startMs)} – ${clock(part.lines.last().endMs)}**\n"

    private fun List<Thinking.Draft>.texts() = map { it.text }

    private fun below(text: String, next: String): String = if (text.isEmpty()) next else "${text.trimEnd()}\n\n$next"

    /**
     * The last word. The one in use first answers for itself, as if nobody else had been asked. Then it says [which] of all the
     * answers is the right one, and that stays. When it does not say, or is stopped, its own does.
     */
    private suspend fun decide(
        messages: List<LlmMessage>, others: List<Thinking.Draft>, reply: Reply, excerpts: List<Excerpt>, patient: Boolean = false, title: String = "", maxTokens: Int = MAX_ANSWER_TOKENS,
        which: (List<String>) -> LlmMessage,
    ): Said {
        if (others.isEmpty()) return speak(messages, reply, excerpts, patient, title, maxTokens)
        val drafts = _thinking.value?.drafts.orEmpty()
        val name = _thinking.value?.mind.orEmpty()
        val own = Reply()
        val first = speak(messages, own, excerpts, patient = true, maxTokens = maxTokens) { now, text -> now.copy(drafts = drafts + Thinking.Draft(name, text)) }
        if (first == Said.Stopped) return first
        if (first == Said.Answer && reply.text.isEmpty()) reply.before = Reply(title + own.text, own.sources)

        // Its own comes first: where several are right, the first of them is taken.
        val answers = listOf(Thinking.Draft(name, own.text.trim().ifEmpty { "${PromptBuilder.IGNORANCE}." })) + others
        show { it.copy(phase = Thinking.Phase.Reading, fraction = 0f, deciding = true) }
        var said = ""
        var reason = LlmStats.DONE
        llm.generate(messages.dropLast(1) + which(answers.texts()), CHOICE_TOKENS, temperature = 0f).collect { event ->
            when (event) {
                is LlmEvent.Reading -> show { it.copy(fraction = event.done.toFloat() / event.total.coerceAtLeast(1)) }
                is LlmEvent.Text -> said += event.text
                is LlmEvent.Finished -> reason = event.stats.reason
            }
        }
        val chosen = PromptBuilder.chosen(said)?.let(answers::getOrNull) ?: answers.first()
        val nothing = PromptBuilder.admitsIgnorance(chosen.text)
        if (!nothing) {
            reply.text = below(reply.text, title + chosen.text)
            reply.sources = excerpts.map { it.source() }
            reply.wrote += chosen.mind
        }
        show { it.copy(text = reply.text, drafts = drafts, deciding = false) }
        return if (reason != LlmStats.DONE && reason != LlmStats.LENGTH) Said.Stopped else if (nothing) Said.Nothing else Said.Answer
    }

    /**
     * A question about something that was said. When the model finds no answer in what the search brought, it reads what was
     * said last. Only then does it have to say that it does not remember. A recipe is not looked for that long.
     */
    private suspend fun lookUp(question: String, recall: Recall, recalled: Recalled, reader: Reader, reply: Reply, others: List<Thinking.Draft>) {
        // «Πότε είναι το ραντεβού;», «Και πού;»: a small model does not think of what was asked before.
        val asked = listOfNotNull(recalled.after, question).joinToString(" ")
        val (first, messages) = reader.search(question, recalled, others.texts())
        if (first.isNotEmpty() && decide(messages, others, reply, first, patient = true) { reader.prompt.answer(question, first, recalled.after, it) } != Said.Nothing) return
        if (recalled.free) {
            speak(reader.prompt.help(asked), reply)
            return
        }
        val (second, more) = reader.search(question, recall.latest(first), after = recalled.after)
        if (second.isNotEmpty() && speak(more, reply, second, patient = true) != Said.Nothing) return
        speak(reader.prompt.nothing(asked), reply)
    }

    /** What one conversation was about. One that is too long to be read at once is told part by part, while it is being read. */
    private suspend fun sumUp(question: String, recall: Recall, recalled: Recalled, reader: Reader, reply: Reply, others: List<List<Thinking.Draft>>) {
        val prompt = reader.prompt
        // It reads the same parts as the others have, or it could not tell which of them is right.
        val alone = others.isEmpty()
        val room = if (alone) reader.chars(SUMMARY_SECONDS, MAX_SUMMARY_TOKENS) else SHARED_CHARS
        val parts = recall.parts(recalled.about!!, room) { prompt.excerpt(it).length }
        if (parts.size <= 1) {
            val theirs = others.firstOrNull().orEmpty()
            val (excerpts, messages) = reader.lay(recalled, room, theirs.texts()) { prompt.summary(question, it) }
            if (excerpts.isEmpty()) _error.value = "Αυτή η συνομιλία δεν έχει λόγια." else decide(messages, theirs, reply, excerpts) { prompt.summary(question, excerpts, it) }
            return
        }
        val read = spread(parts, if (alone) (reader.chars(PATIENCE_SECONDS, Float.MAX_VALUE) / prompt.excerpt(parts.first()).length).coerceIn(2, MOST_PARTS) else SHARED_PARTS)
        val points = points(read.size)
        read.forEachIndexed { i, part ->
            show { it.copy(part = i + 1, parts = read.size) }
            val messages = listOf(prompt.system, prompt.part(part, i + 1, read.size, points))
            val said = decide(messages, others.getOrNull(i).orEmpty(), reply, listOf(parts.first()), title = heading(part), maxTokens = points * POINT_TOKENS) { prompt.part(part, i + 1, read.size, points, it) }
            if (said == Said.Stopped) return
        }
    }

    /** How much this model can read on this phone, and what was said between the two of them before. */
    private inner class Reader(val prompt: PromptBuilder, private val history: List<LlmMessage>, private val charsPerToken: Float, private val tokensPerSecond: Float, private val context: Int) {
        /** The letters that are read in so many seconds. */
        fun chars(seconds: Float, mostTokens: Float): Int = ((tokensPerSecond * seconds).coerceIn(MIN_TOKENS, mostTokens) * charsPerToken).toInt()

        fun with(question: LlmMessage): List<LlmMessage> = listOf(prompt.system) + history + question

        /** The excerpts for a question about something that was said. */
        suspend fun search(question: String, recalled: Recalled, others: List<String> = emptyList(), after: String? = recalled.after): Pair<List<Excerpt>, List<LlmMessage>> =
            lay(recalled, chars(READING_SECONDS, MAX_EXCERPT_TOKENS), others) { prompt.answer(question, it, after) }

        /** The same for a question about several conversations at once. */
        suspend fun survey(question: String, recalled: Recalled, others: List<String> = emptyList()): Pair<List<Excerpt>, List<LlmMessage>> =
            lay(recalled, chars(SUMMARY_SECONDS, MAX_SUMMARY_TOKENS), others) { prompt.overview(question, it) }

        /**
         * The excerpts there is room for, and the message that they go into. A text of rare words takes more room than its
         * letters say. When the answers of [others] are going to be read below them, these have to fit in as well.
         */
        suspend fun lay(recalled: Recalled, maxChars: Int, others: List<String> = emptyList(), write: (List<Excerpt>) -> LlmMessage): Pair<List<Excerpt>, List<LlmMessage>> {
            val later = if (others.isEmpty()) 0 else others.sumOf { llm.countTokens(it) } + WHICH_TOKENS + CHOICE_TOKENS
            var room = maxChars
            while (true) {
                val excerpts = recalled.within(room) { prompt.excerpt(it).length }
                val messages = with(write(excerpts))
                val tokens = llm.countTokens(messages)
                val most = context - MAX_ANSWER_TOKENS - SPARE_TOKENS - later
                if (tokens <= most || room < 300) return excerpts to messages
                room = (room.toLong() * most / tokens * 9 / 10).toInt()
            }
        }
    }

    private suspend fun reader(history: List<ChatMessage>): Reader {
        val prompt = prompt()
        // Nobody counts when the model has been taken away just now, because somebody has chosen another one. Then the usual number has to do.
        val tokens = llm.countTokens(prompt.system.content)
        val charsPerToken = if (tokens > 0) prompt.system.content.length.toFloat() / tokens else USUAL_CHARS_PER_TOKEN
        val model = (llm.state.value as? LlmState.Ready)?.model
        // Reading should take a few seconds, not a minute: slower phones get to read less.
        val speed = model?.tuning?.let { if (it.gpuWins) it.gpuPromptSpeed else it.promptSpeed } ?: 60f
        return Reader(prompt, prompt.history(history, (HISTORY_TOKENS * charsPerToken).toInt()), charsPerToken, speed, model?.contextSize ?: 4096)
    }

    /** What came of letting the model speak: something, only «Δεν το θυμάμαι», or it was stopped or broke down. */
    private enum class Said { Answer, Nothing, Stopped }

    /**
     * Lets the model speak, below what the [reply] says already and a [title].
     *
     * @param patient keep back what may become «Δεν το θυμάμαι»: there is something else to try
     * @param who another one than that in use
     * @param hear where the reader sees what it says
     */
    private suspend fun speak(
        messages: List<LlmMessage>, reply: Reply, excerpts: List<Excerpt> = emptyList(), patient: Boolean = false, title: String = "", maxTokens: Int = MAX_ANSWER_TOKENS,
        who: File? = null, hear: (Thinking, String) -> Thinking = { now, text -> now.copy(text = text) },
    ): Said {
        val sources = excerpts.map { it.source() }
        val before = below(reply.text, title)
        show { it.copy(phase = Thinking.Phase.Reading, fraction = 0f, sources = sources) }
        var said = ""
        var reason = LlmStats.DONE
        llm.generate(messages, maxTokens, who = who).collect { event ->
            when (event) {
                is LlmEvent.Reading -> show { it.copy(fraction = event.done.toFloat() / event.total.coerceAtLeast(1)) }
                is LlmEvent.Text -> {
                    said += event.text
                    if (said.isNotBlank() && !(patient && PromptBuilder.mayAdmitIgnorance(said))) {
                        reply.text = before + said.trimStart()
                        reply.sources = sources
                        show { hear(it.copy(phase = Thinking.Phase.Speaking, fraction = null), reply.text) }
                    }
                }
                is LlmEvent.Finished -> {
                    finished(event.stats)
                    reason = event.stats.reason
                }
            }
        }
        val nothing = patient && (said.isBlank() || PromptBuilder.admitsIgnorance(said))
        if (said.isNotBlank() && !nothing) {
            // It may still have been kept back when it ended.
            reply.text = before + if (reason == LlmStats.LENGTH) PromptBuilder.withoutHalfALine(said.trimStart()) else said.trimStart()
            reply.sources = sources
        }
        return if (reason != LlmStats.DONE && reason != LlmStats.LENGTH) Said.Stopped else if (nothing) Said.Nothing else Said.Answer
    }

    private fun finished(stats: LlmStats) {
        _lastStats.value = stats
        if (stats.reason == LlmStats.ERROR) _error.value = "Η απάντηση διακόπηκε από σφάλμα του μοντέλου."
        if (stats.reason == LlmStats.TOO_LONG) _error.value = "Η ερώτηση είναι πολύ μεγάλη για αυτό το μοντέλο."
    }

    /** Without a language model the memory can still be searched: then the answer is what was said, word for word. */
    private suspend fun quote(recalled: Recalled) {
        val best = recalled.excerpts.take(2)
        val text = if (best.isEmpty()) {
            "Δεν βρήκα κάτι σχετικό στις συνομιλίες. Για να μπορώ να συζητάω μαζί σου, πρόσθεσε ένα μοντέλο συνομιλίας στο Εργαστήριο."
        } else {
            best.joinToString("\n\n") { excerpt ->
                excerpt.lines.take(6).joinToString("\n") { "${it.speakerName}: ${it.text}" }
            }
        }
        chat.addAnswer(text, best.map { it.source() })
    }

    private suspend fun prompt() = PromptBuilder(people.self.first()?.name)

    private inline fun show(change: (Thinking) -> Thinking) = _thinking.update { it?.let(change) }

    private companion object {
        /** How long a question may be read for, and a conversation or a whole day. */
        const val READING_SECONDS = 10f
        const val SUMMARY_SECONDS = 25f
        const val PATIENCE_SECONDS = 240f
        const val MIN_TOKENS = 450f
        const val USUAL_CHARS_PER_TOKEN = 2f
        const val MAX_EXCERPT_TOKENS = 1800f
        const val MAX_SUMMARY_TOKENS = 2600f

        /** Those who think together read the same letters of a conversation at once, somewhat less than [MAX_SUMMARY_TOKENS], and of a very long one so many parts. */
        const val SHARED_CHARS = 6_000
        const val SHARED_PARTS = 6
        const val MOST_PARTS = 12

        /** About how much a long conversation is told in. */
        const val MOST_POINTS = 15
        const val POINT_TOKENS = 55
        const val HISTORY_TOKENS = 350
        const val MAX_ANSWER_TOKENS = 400

        /** To name one of several answers, and to ask for that. */
        const val CHOICE_TOKENS = 16
        const val WHICH_TOKENS = 120
        const val SPARE_TOKENS = 32
        const val MAX_SOURCES = 3

        /** How far into a conversation: 7:05, or 1:02:33. */
        fun clock(ms: Long): String = (ms / 1000).let { s ->
            if (s < 3600) String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60) else String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        }
    }
}

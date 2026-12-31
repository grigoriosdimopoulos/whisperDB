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
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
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
) {
    enum class Phase { Searching, Waking, Tuning, Reading, Speaking }
}

/**
 * Answers questions about the conversations: searches them, gives the best
 * excerpts to the language model and passes on what it says. Lives outside the
 * screens, so an answer continues while the person looks at something else.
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

    private var job: Job? = null

    /** Which conversation a question was about, and whether about all of it: for when it is asked again, and for the one that comes after it. */
    private class About(val dialogueId: Long, val whole: Boolean)
    private val abouts = ConcurrentHashMap<String, About>()

    /** Loads the model and lets it read the fixed part of the prompt while the person is still typing. */
    fun prepare() {
        scope.launch {
            if (_thinking.value != null || models.active(ModelKind.Chat) == null) return@launch
            if (llm.wakeUp() && _thinking.value == null) {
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
        job?.cancel()
        llm.stop()
        _error.value = null
        abouts.clear()
        scope.launch { chat.clear() }
    }

    fun dismissError() {
        _error.value = null
    }

    /** What the reader sees of an answer, and where it comes from. */
    private class Reply(var text: String = "", var sources: List<Source> = emptyList())

    /** @param about the only conversation the answer may come from */
    private suspend fun answer(question: String, history: List<ChatMessage>, about: Long? = null) {
        val reply = Reply()
        val awake = wakefulness.hold("answer")
        try {
            val recall = keeper.recall()
            val earlier = history.filter { it.role == ChatRole.User }.map { it.text }
            val recalled = withContext(Dispatchers.Default) {
                if (about != null) recall.whole(about) else recall.recall(question, earlier, earlier.lastOrNull()?.let { abouts[it] }?.dialogueId)
            }
            recalled.about?.let { abouts[question] = About(it, recalled.wish == Wish.Summary) }

            if (models.active(ModelKind.Chat) == null) {
                quote(recalled)
                return
            }
            if (!wakeUp()) return

            // The mind may still be reading its instructions; what was found can be shown already.
            show { it.copy(phase = Thinking.Phase.Reading, fraction = null, sources = recalled.excerpts.map { found -> found.source() }) }
            val reader = reader(history.takeLast(6))
            when (recalled.wish) {
                Wish.Chat -> speak(reader.with(reader.prompt.chat(question)), reply)
                Wish.Summary -> sumUp(question, recall, recalled, reader, reply)
                Wish.Overview -> {
                    val (excerpts, messages) = reader.lay(recalled, reader.chars(SUMMARY_SECONDS, MAX_SUMMARY_TOKENS)) { reader.prompt.overview(question, it) }
                    if (excerpts.isEmpty()) reply.text = "${PromptBuilder.IGNORANCE}." else speak(messages, reply, excerpts)
                }
                Wish.Answer -> lookUp(question, recall, recalled, reader, reply)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _error.value = e.inWords("Κάτι πήγε στραβά.")
        } finally {
            withContext(NonCancellable) {
                val text = reply.text.trim()
                if (text.isNotEmpty()) chat.addAnswer(text, if (PromptBuilder.admitsIgnorance(text)) emptyList() else reply.sources.take(MAX_SOURCES))
                _thinking.value = null
            }
            awake.close()
        }
    }

    private suspend fun wakeUp(): Boolean {
        val watcher = scope.launch {
            llm.state.collect { state ->
                when (state) {
                    is LlmState.Waking -> show { it.copy(phase = Thinking.Phase.Waking, fraction = state.progress) }
                    is LlmState.Tuning -> show { it.copy(phase = Thinking.Phase.Tuning, fraction = null) }
                    else -> Unit
                }
            }
        }
        val ready = try {
            llm.wakeUp(urgent = true)
        } finally {
            watcher.cancel()
        }
        if (!ready) _error.value = (llm.state.value as? LlmState.Failed)?.reason ?: "Το μοντέλο συνομιλίας δεν άνοιξε."
        return ready
    }

    /**
     * A question about something that was said. When the model finds no answer in what the search brought, it reads what was
     * said last. Only then does it have to say that it does not remember. A recipe is not looked for that long.
     */
    private suspend fun lookUp(question: String, recall: Recall, recalled: Recalled, reader: Reader, reply: Reply) {
        val room = reader.chars(READING_SECONDS, MAX_EXCERPT_TOKENS)
        // «Πότε είναι το ραντεβού;», «Και πού;»: a small model does not think of what was asked before.
        val asked = listOfNotNull(recalled.after, question).joinToString(" ")
        val (first, messages) = reader.lay(recalled, room) { reader.prompt.answer(question, it, recalled.after) }
        if (first.isNotEmpty() && speak(messages, reply, first, patient = true) != Said.Nothing) return
        if (recalled.free) {
            speak(reader.prompt.help(asked), reply)
            return
        }
        val (second, more) = reader.lay(recall.latest(first), room) { reader.prompt.answer(question, it, recalled.after) }
        if (second.isNotEmpty() && speak(more, reply, second, patient = true) != Said.Nothing) return
        speak(reader.prompt.nothing(asked), reply)
    }

    /** What one conversation was about. One that is too long to be read at once is told part by part, while it is being read. */
    private suspend fun sumUp(question: String, recall: Recall, recalled: Recalled, reader: Reader, reply: Reply) {
        val prompt = reader.prompt
        val room = reader.chars(SUMMARY_SECONDS, MAX_SUMMARY_TOKENS)
        val parts = recall.parts(recalled.about!!, room) { prompt.excerpt(it).length }
        if (parts.size <= 1) {
            val (excerpts, messages) = reader.lay(recalled, room) { prompt.summary(question, it) }
            if (excerpts.isEmpty()) _error.value = "Αυτή η συνομιλία δεν έχει λόγια." else speak(messages, reply, excerpts)
            return
        }
        // Of a very long one only some parts can be read in the time that somebody waits, and those come from its whole length.
        val most = (reader.chars(PATIENCE_SECONDS, Float.MAX_VALUE) / prompt.excerpt(parts.first()).length).coerceIn(2, MOST_PARTS)
        val read = if (parts.size <= most) parts else (0 until most).map { parts[it * (parts.size - 1) / (most - 1)] }
        val points = (MOST_POINTS / read.size).coerceIn(2, 5)
        read.forEachIndexed { i, part ->
            show { it.copy(part = i + 1, parts = read.size) }
            val title = "**${clock(part.startMs)} – ${clock(part.lines.last().endMs)}**\n"
            val messages = listOf(prompt.system, prompt.part(part, i + 1, read.size, points))
            if (speak(messages, reply, listOf(parts.first()), title = title, maxTokens = points * POINT_TOKENS) != Said.Answer) return
        }
    }

    /** How much this model can read on this phone, and what was said between the two of them before. */
    private inner class Reader(val prompt: PromptBuilder, private val history: List<LlmMessage>, private val charsPerToken: Float, private val tokensPerSecond: Float, private val context: Int) {
        /** The letters that are read in so many seconds. */
        fun chars(seconds: Float, mostTokens: Float): Int = ((tokensPerSecond * seconds).coerceIn(MIN_TOKENS, mostTokens) * charsPerToken).toInt()

        fun with(question: LlmMessage): List<LlmMessage> = listOf(prompt.system) + history + question

        /** The excerpts there is room for, and the message that they go into. A text of rare words takes more room than its letters say. */
        suspend fun lay(recalled: Recalled, maxChars: Int, write: (List<Excerpt>) -> LlmMessage): Pair<List<Excerpt>, List<LlmMessage>> {
            var room = maxChars
            while (true) {
                val excerpts = recalled.within(room) { prompt.excerpt(it).length }
                val messages = with(write(excerpts))
                val tokens = llm.countTokens(messages)
                val most = context - MAX_ANSWER_TOKENS - SPARE_TOKENS
                if (tokens <= most || room < 300) return excerpts to messages
                room = (room.toLong() * most / tokens * 9 / 10).toInt()
            }
        }
    }

    private suspend fun reader(history: List<ChatMessage>): Reader {
        val prompt = prompt()
        val charsPerToken = prompt.system.content.length.toFloat() / llm.countTokens(prompt.system.content).coerceAtLeast(1)
        val model = (llm.state.value as? LlmState.Ready)?.model
        // Reading should take a few seconds, not a minute: slower phones get to read less.
        val speed = model?.tuning?.let { if (it.gpuWins) it.gpuPromptSpeed else it.promptSpeed } ?: 60f
        return Reader(prompt, prompt.history(history, (HISTORY_TOKENS * charsPerToken).toInt()), charsPerToken, speed, model?.contextSize ?: 4096)
    }

    /** What came of letting the model speak: something, only «Δεν το θυμάμαι», or it was stopped or broke down. */
    private enum class Said { Answer, Nothing, Stopped }

    /**
     * Lets the model speak to the reader, below what it has said before and a [title].
     *
     * @param patient keep back what may become «Δεν το θυμάμαι»: there is something else to try
     */
    private suspend fun speak(
        messages: List<LlmMessage>, reply: Reply, excerpts: List<Excerpt> = emptyList(), patient: Boolean = false, title: String = "", maxTokens: Int = MAX_ANSWER_TOKENS,
    ): Said {
        val sources = excerpts.map { it.source() }
        val before = if (reply.text.isEmpty()) title else "${reply.text.trimEnd()}\n\n$title"
        show { it.copy(phase = Thinking.Phase.Reading, fraction = 0f, sources = sources) }
        var said = ""
        var reason = LlmStats.DONE
        llm.generate(messages, maxTokens).collect { event ->
            when (event) {
                is LlmEvent.Reading -> show { it.copy(fraction = event.done.toFloat() / event.total.coerceAtLeast(1)) }
                is LlmEvent.Text -> {
                    said += event.text
                    if (said.isNotBlank() && !(patient && PromptBuilder.mayAdmitIgnorance(said))) {
                        reply.text = before + said.trimStart()
                        reply.sources = sources
                        show { it.copy(phase = Thinking.Phase.Speaking, fraction = null, text = reply.text) }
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
        const val MAX_EXCERPT_TOKENS = 1800f
        const val MAX_SUMMARY_TOKENS = 2600f
        const val MOST_PARTS = 12

        /** About how much a long conversation is told in. */
        const val MOST_POINTS = 15
        const val POINT_TOKENS = 55
        const val HISTORY_TOKENS = 350
        const val MAX_ANSWER_TOKENS = 400
        const val SPARE_TOKENS = 32
        const val MAX_SOURCES = 3

        /** How far into a conversation: 7:05, or 1:02:33. */
        fun clock(ms: Long): String = (ms / 1000).let { s ->
            if (s < 3600) String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60) else String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        }
    }
}

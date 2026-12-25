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
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.llm.LlmEvent
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.llm.LlmStats
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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
    private val llm: LlmEngine,
    private val wakefulness: Wakefulness,
) {
    private val memory: StateFlow<Recall?> = combine(dialogues.memory, people.people) { lines, persons ->
        Recall(MemoryIndex(lines), lines, persons.associate { it.id to it.name })
    }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.WhileSubscribed(60_000), null)

    val messages: Flow<List<ChatMessage>> = chat.messages

    private val _thinking = MutableStateFlow<Thinking?>(null)
    val thinking: StateFlow<Thinking?> = _thinking

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** How the last answer went, for those who want to know. */
    private val _lastStats = MutableStateFlow<LlmStats?>(null)
    val lastStats: StateFlow<LlmStats?> = _lastStats

    private var job: Job? = null

    /** The last question that was about one conversation, in case it is asked again. */
    private var lastAbout: Pair<String, Long>? = null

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
            answer(question.text, all.takeWhile { it.id < question.id }, lastAbout?.takeIf { it.first == question.text }?.second)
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
        scope.launch { chat.clear() }
    }

    fun dismissError() {
        _error.value = null
    }

    /** @param about the only conversation the answer may come from */
    private suspend fun answer(question: String, history: List<ChatMessage>, about: Long? = null) {
        lastAbout = about?.let { question to it }
        var said = ""
        var sources = emptyList<Source>()
        val awake = wakefulness.hold("answer")
        try {
            val recall = memory.filterNotNull().first()
            val previous = history.lastOrNull { it.role == ChatRole.User }?.text
            val recalled = withContext(Dispatchers.Default) {
                if (about != null) Recalled(recall.sample(about, 1_200) { it.lines.sumOf { line -> line.text.length } }, searched = true) else recall.recall(question, previous)
            }

            if (models.active(ModelKind.Chat) == null) {
                quote(recalled)
                return
            }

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
            if (!ready) {
                _error.value = (llm.state.value as? LlmState.Failed)?.reason ?: "Το μοντέλο συνομιλίας δεν άνοιξε."
                return
            }

            // The mind may still be reading its instructions; what was found can be shown already.
            show { it.copy(phase = Thinking.Phase.Reading, fraction = null, sources = recalled.excerpts.map { found -> found.source() }) }
            val prompt = prompt()
            val charsPerToken = prompt.system.content.length.toFloat() / llm.countTokens(prompt.system.content).coerceAtLeast(1)
            // Reading should take a few seconds, not a minute: slower phones get to read less.
            val speed = (llm.state.value as? LlmState.Ready)?.model?.tuning?.let { if (it.gpuWins) it.gpuPromptSpeed else it.promptSpeed } ?: 60f
            val excerpts = if (about != null) {
                val budget = (speed * SUMMARY_SECONDS).coerceIn(MIN_EXCERPT_TOKENS, MAX_SUMMARY_TOKENS) * charsPerToken
                recall.sample(about, budget.toInt()) { prompt.excerpt(it).length }
            } else {
                val budget = (speed * READING_SECONDS).coerceIn(MIN_EXCERPT_TOKENS, MAX_EXCERPT_TOKENS) * charsPerToken
                fit(prompt, recalled.excerpts, budget.toInt())
            }
            sources = excerpts.map { it.source() }
            show { it.copy(phase = Thinking.Phase.Reading, fraction = 0f, sources = sources) }

            val messages = listOf(prompt.system) +
                prompt.history(history.takeLast(6), (HISTORY_TOKENS * charsPerToken).toInt()) +
                prompt.question(question, excerpts, recalled.searched)
            llm.generate(messages, MAX_ANSWER_TOKENS).collect { event ->
                when (event) {
                    is LlmEvent.Reading -> show { it.copy(fraction = event.done.toFloat() / event.total.coerceAtLeast(1)) }
                    is LlmEvent.Text -> {
                        said += event.text
                        show { it.copy(phase = Thinking.Phase.Speaking, fraction = null, text = said) }
                    }
                    is LlmEvent.Finished -> {
                        _lastStats.value = event.stats
                        if (event.stats.reason == LlmStats.ERROR) _error.value = "Η απάντηση διακόπηκε από σφάλμα του μοντέλου."
                        if (event.stats.reason == LlmStats.TOO_LONG) _error.value = "Η ερώτηση είναι πολύ μεγάλη για αυτό το μοντέλο."
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _error.value = e.inWords("Κάτι πήγε στραβά.")
        } finally {
            withContext(NonCancellable) {
                val text = said.trim()
                if (text.isNotEmpty()) chat.addAnswer(text, if (admitsIgnorance(text)) emptyList() else sources.take(MAX_SOURCES))
                _thinking.value = null
            }
            awake.close()
        }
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

    /** Takes excerpts in order of relevance until the space is used up; the last one may be cut. */
    private fun fit(prompt: PromptBuilder, excerpts: List<Excerpt>, maxChars: Int): List<Excerpt> {
        val out = ArrayList<Excerpt>()
        var left = maxChars
        for (excerpt in excerpts) {
            var candidate = excerpt
            while (candidate.lines.size > 1 && prompt.excerpt(candidate).length > left) candidate = candidate.copy(lines = candidate.lines.dropLast(1))
            val length = prompt.excerpt(candidate).length
            if (length > left && out.isNotEmpty()) break
            out += candidate
            left -= length
            if (left < 150) break
        }
        return out
    }

    private suspend fun prompt() = PromptBuilder(people.self.first()?.name)

    private inline fun show(change: (Thinking) -> Thinking) = _thinking.update { it?.let(change) }

    private fun admitsIgnorance(text: String) = text.length < 160 && ("Δεν το θυμάμαι" in text || "δεν το θυμάμαι" in text)

    private companion object {
        const val READING_SECONDS = 6f
        const val MIN_EXCERPT_TOKENS = 350f
        const val MAX_EXCERPT_TOKENS = 1600f
        const val SUMMARY_SECONDS = 25f
        const val MAX_SUMMARY_TOKENS = 2600f
        const val HISTORY_TOKENS = 350
        const val MAX_ANSWER_TOKENS = 400
        const val MAX_SOURCES = 3
    }
}

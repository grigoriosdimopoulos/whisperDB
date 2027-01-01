package com.whisperlm.app.ui.screens.oracle

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.data.PeopleRepository
import com.whisperlm.app.domain.ChatMessage
import com.whisperlm.app.domain.ChatRole
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Person
import com.whisperlm.app.memory.Council
import com.whisperlm.app.memory.Mnemosyne
import com.whisperlm.app.memory.Thinking
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.llm.LlmStats
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.ui.components.Format
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn

/** The conversation as it is shown: what is stored, and what is being said right now. */
data class Exchange(val messages: List<ChatMessage>, val thinking: Thinking?) {
    companion object {
        /**
         * An answer is stored just before or after the moment it stops being «thinking».
         * Whatever comes first, it must neither be there twice nor disappear for a moment.
         */
        fun next(before: Exchange?, messages: List<ChatMessage>, thinking: Thinking?): Exchange {
            val open = messages.lastOrNull()?.role == ChatRole.User
            val shown = when {
                !open -> null
                thinking != null -> thinking
                before?.thinking?.text?.isNotBlank() == true && before.messages.lastOrNull()?.id == messages.last().id -> before.thinking
                else -> null
            }
            return Exchange(messages, shown)
        }
    }
}

/** What there is to talk about, and how many conversations are still being written down. */
data class Memory(val dialogues: Int, val suggestions: List<String>, val forming: Int = 0)

@HiltViewModel
class OracleModel @Inject constructor(
    private val mnemosyne: Mnemosyne,
    llm: LlmEngine,
    models: ModelStore,
    dialogues: DialogueRepository,
    people: PeopleRepository,
) : ViewModel() {
    val exchange: StateFlow<Exchange?> = combine(mnemosyne.messages, mnemosyne.thinking) { m, t -> m to t }
        .scan(null as Exchange?) { before, (messages, thinking) -> Exchange.next(before, messages, thinking) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val busy: StateFlow<Boolean> = mnemosyne.thinking.map { it != null }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val error: StateFlow<String?> = mnemosyne.error
    val lastStats: StateFlow<LlmStats?> = mnemosyne.lastStats
    val engine: StateFlow<LlmState> = llm.state

    /** File name of the chat model; empty when there is none, null while we do not know. */
    val chatModel: StateFlow<String?> = models.models.map { list -> list.firstOrNull { it.kind == ModelKind.Chat && it.active }?.name.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** What the minds are called that think about the next question, and first the one in use. */
    val minds: StateFlow<List<String>> = models.minds.map { all -> all.reversed().map { Recommended.title(it) } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Who has thought about the last question. */
    val council: StateFlow<Council?> = mnemosyne.council

    val memory: StateFlow<Memory?> = combine(dialogues.dialogues, people.people, models.models) { d, p, m ->
        val ready = d.filter { it.state.hasText }
        val hears = m.any { it.kind == ModelKind.Speech && it.active }
        Memory(ready.size, suggest(ready, p), if (hears) d.count { it.state == DialogueState.Waiting } else 0)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun ask(question: String) = mnemosyne.ask(question)
    fun again() = mnemosyne.again()
    fun stop() = mnemosyne.stop()
    fun clear() = mnemosyne.clear()
    fun prepare() = mnemosyne.prepare()
    fun dismissError() = mnemosyne.dismissError()

    companion object {
        /** Questions that really have an answer in what is stored. */
        fun suggest(ready: List<Dialogue>, people: List<Person>, today: LocalDate = LocalDate.now()): List<String> {
            if (ready.isEmpty()) return emptyList()
            val out = arrayListOf("Κάνε μου σύνοψη της τελευταίας συνομιλίας")
            val days = ready.map { Format.dayKey(it.recordedAt) }.toSet()
            if (today.toEpochDay() in days) out += "Τι είπαμε σήμερα;"
            if (today.toEpochDay() - 1 in days) out += "Τι είπαμε χθες;"
            people.filter { !it.isSelf && it.speechMs > 0 }.sortedByDescending { it.lastSeen ?: 0 }.take(2).forEach { out += "${it.name}: τι είπε τελευταία;" }
            out += "Τι συμφωνήσαμε να κάνουμε;"
            out += "Ποια ραντεβού αναφέραμε;"
            if (out.size < 5) out += "Για ποια θέματα μιλήσαμε;"
            return out.take(5)
        }
    }
}

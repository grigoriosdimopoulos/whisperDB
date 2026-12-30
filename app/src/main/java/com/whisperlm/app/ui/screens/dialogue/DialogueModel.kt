package com.whisperlm.app.ui.screens.dialogue

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.audio.Player
import com.whisperlm.app.core.audio.PlaybackState
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNote
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.data.PeopleRepository
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.Line
import com.whisperlm.app.domain.Person
import com.whisperlm.app.memory.Mnemosyne
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.processing.Processor
import com.whisperlm.app.processing.Progress
import com.whisperlm.app.processing.VoiceSuggestions
import com.whisperlm.app.processing.together
import com.whisperlm.app.ui.components.Format
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where somebody is reading, to go on there after the phone has been folded or unfolded. */
class ReadingPlace {
    var item = 0
    var offset = 0

    /** The moment this visit has already been led to. */
    var arrived: Long? = null
}

/**
 * What the hearing models are called that will listen when somebody asks for a conversation again: the one in use, and
 * with it those that listen along, the best one first.
 * Nothing is promised when the one in use is noted as not working on this phone: it is tried first, or passed over
 * when there is another, and nobody can tell beforehand who listens then.
 */
internal fun listensNext(models: List<ModelFile>, notes: Map<String, EarNote>, council: Set<String> = emptySet(), spoken: String = "el"): List<String> {
    val ears = models.filter { it.kind == ModelKind.Speech }
    val first = ears.firstOrNull { it.active }?.takeIf { notes[it.name]?.trial?.failed(it.sharp) != true } ?: return emptyList()
    return (listOf(first) + together(ears, notes, council, spoken)).distinct().sortedBy { Recommended.rank(it) }.map { Recommended.title(it) }
}

@HiltViewModel(assistedFactory = DialogueModel.Factory::class)
class DialogueModel @AssistedInject constructor(
    @Assisted private val id: Long,
    @ApplicationContext private val context: Context,
    private val repository: DialogueRepository,
    private val people: PeopleRepository,
    private val processor: Processor,
    private val suggestions: VoiceSuggestions,
    private val files: AppFiles,
    private val mnemosyne: Mnemosyne,
    settings: AppSettings,
    models: ModelStore,
    ears: EarNotes,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(id: Long): DialogueModel
    }

    private val player = Player(context, viewModelScope)
    val playback: StateFlow<PlaybackState> = player.state

    /** Null while the database is still being asked, and when there is no such conversation: see [missing]. */
    val dialogue: StateFlow<Dialogue?> = repository.observe(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** True once the database has answered that this conversation does not exist, or no longer. */
    val missing: StateFlow<Boolean> = repository.observe(id).map { it == null }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val lines: StateFlow<List<Line>?> = repository.observeLines(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val progress: StateFlow<Progress?> = processor.progress.map { it[id] }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val error: StateFlow<String?> = processor.errors.map { it[id] }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val known: StateFlow<List<Person>> = people.people.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Whether the hearing model that is given all of a recording knows the language that is spoken: only then is it worth pointing to. */
    val sharpKnows: StateFlow<Boolean> = settings.settings.map { it.language in Recommended.SHARP_LANGUAGES }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** What the hearing models are called that will listen when somebody asks for this conversation again, see [listensNext]. */
    val hearsWith: StateFlow<List<String>> = combine(models.models, ears.all, settings.settings) { all, notes, now -> listensNext(all, notes, now.council, now.language) }
        .flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** «Μήπως είναι η Μαρία;» for voices without a name. */
    val guesses: StateFlow<Map<Int, Person>> = combine(
        repository.observe(id).map { d -> d?.state to d?.speakers?.map { it.index to it.personId } }.distinctUntilChanged(), people.people,
    ) { _, persons -> persons }.mapLatest { persons ->
        val byId = persons.associateBy { it.id }
        suggestions.forDialogue(id).mapNotNull { (speaker, person) -> byId[person]?.let { speaker to it } }.toMap()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val place = ReadingPlace()

    private val _deleting = MutableStateFlow(false)
    val deleting: StateFlow<Boolean> = _deleting

    /** Makes the sound ready, so that the first touch plays at once. */
    fun load() {
        viewModelScope.launch { audio()?.let(player::load) }
    }

    fun toggle() {
        viewModelScope.launch {
            audio()?.let(player::load)
            player.toggle()
        }
    }

    fun seek(ms: Long) = player.seekTo(ms)

    fun play(fromMs: Long, untilMs: Long? = null) {
        viewModelScope.launch { audio()?.let { player.play(it, fromMs, untilMs) } }
    }

    fun pause() = player.pause()
    fun setSpeed(speed: Float) = player.setSpeed(speed)

    private suspend fun audio() = repository.get(id)?.audioFile?.let(files::recording)?.takeIf { it.exists() }

    fun name(speaker: Int, name: String) {
        viewModelScope.launch { if (name.isNotBlank()) repository.assignSpeaker(id, speaker, people.findOrCreate(name)) }
    }

    fun assign(speaker: Int, personId: Long?) {
        viewModelScope.launch { repository.assignSpeaker(id, speaker, personId) }
    }

    fun edit(line: Long, text: String) {
        viewModelScope.launch { repository.editLine(line, text) }
    }

    fun move(line: Long, speaker: Int) {
        viewModelScope.launch { repository.moveLine(line, speaker) }
    }

    fun rename(title: String, recordedAt: Long) {
        viewModelScope.launch { if (title.isNotBlank()) repository.rename(id, title, recordedAt) }
    }

    fun listenAgain() {
        player.pause()
        viewModelScope.launch { processor.again(listOf(id)) }
    }

    fun summarize() {
        mnemosyne.askAbout(id, "Κάνε μου μια σύντομη σύνοψη της συνομιλίας «${dialogue.value?.title.orEmpty()}».")
    }

    fun forget(onGone: () -> Unit) {
        player.pause()
        _deleting.value = true
        viewModelScope.launch {
            // Also when somebody leaves this screen in the same moment.
            withContext(NonCancellable) {
                processor.cancel(id)
                repository.delete(id)
            }
            onGone()
        }
    }

    /** The conversation as text, to be sent somewhere. */
    fun asText(): String {
        val d = dialogue.value ?: return ""
        val names = d.speakers.associate { it.index to it.label }
        return buildString {
            append(d.title).append('\n').append(Format.day(d.recordedAt, java.time.LocalDate.MIN)).append(", ").append(Format.clock(d.recordedAt)).append("\n\n")
            var before: Int? = null
            for (line in lines.value.orEmpty()) {
                if (line.speaker != before) {
                    if (before != null) append("\n\n")
                    append(names[line.speaker] ?: "").append(": ")
                    before = line.speaker
                } else {
                    append(' ')
                }
                append(line.text)
            }
        }
    }

    /** Copies the sound to a place outside the app. */
    suspend fun exportSound(target: Uri) = withContext(Dispatchers.IO) {
        val source = audio() ?: throw Complaint("Η ηχογράφηση λείπει.")
        val output = context.contentResolver.openOutputStream(target, "wt") ?: throw Complaint("Δεν μπορώ να γράψω εκεί.")
        output.use { out -> source.inputStream().use { it.copyTo(out, 1 shl 16) } }
        Unit
    }

    override fun onCleared() = player.release()
}

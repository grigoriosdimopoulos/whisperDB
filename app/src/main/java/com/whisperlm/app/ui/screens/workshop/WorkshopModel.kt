package com.whisperlm.app.ui.screens.workshop

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.whisperlm.app.core.CrashGuard
import com.whisperlm.app.core.Journal
import com.whisperlm.app.core.di.AppScope
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNote
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.core.settings.GpuMode
import com.whisperlm.app.core.settings.Settings
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.ml.NativeRuntime
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.llm.Tuning
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelImport
import com.whisperlm.app.ml.models.ModelImporter
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.ml.models.damaged
import com.whisperlm.app.processing.KeepAlive
import com.whisperlm.app.processing.Processor
import com.whisperlm.app.processing.Trying
import com.whisperlm.app.processing.Tryout
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How much room everything takes, in bytes. */
data class Room(val recordings: Long, val models: Long, val free: Long)

/**
 * The conversations that the hearing model in use would write better than they are, see [Recommended.betters], where
 * [language] is spoken. What such a model has listened to in vain is not offered a second time: either its name stands
 * at the conversation, or how well it hears is noted there next to the weaker model that wrote the text in its place.
 * One of which the [notes] say that it does not work on this phone would write nothing better.
 */
internal fun writtenWorse(all: List<Dialogue>, models: List<ModelFile>, language: String, notes: Map<String, EarNote>): List<Long> {
    val ear = models.firstOrNull { it.kind == ModelKind.Speech && it.active } ?: return emptyList()
    if (notes[ear.name]?.trial?.failed(ear.sharp) == true) return emptyList()
    val inVain = { dialogue: Dialogue -> (dialogue.heard?.inVain ?: 0) in 1..Recommended.rank(ear) }
    return all.filter { it.state == DialogueState.Ready && it.audioFile != null && Recommended.betters(ear, it.ear, it.language, language) && !inVain(it) }.map { it.id }
}

@HiltViewModel
class WorkshopModel @Inject constructor(
    private val store: ModelStore,
    private val importer: ModelImporter,
    private val settings: AppSettings,
    private val llm: LlmEngine,
    private val listener: Processor,
    private val tryout: Tryout,
    private val runtime: NativeRuntime,
    private val guard: CrashGuard,
    private val journal: Journal,
    /** For what must not stop half done when somebody leaves the page. */
    @AppScope private val app: CoroutineScope,
    ears: EarNotes,
    keepAlive: KeepAlive,
    dialogues: DialogueRepository,
    files: AppFiles,
) : ViewModel() {
    val models: StateFlow<List<ModelFile>?> = store.models.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val importing: StateFlow<ModelImport?> = importer.state
    val preferences: StateFlow<Settings?> = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val engine: StateFlow<LlmState> = llm.state
    val testingGpu: StateFlow<Boolean> = llm.testingGpu

    /** What is wrong with a mind, by the name of its file. */
    val troubles: StateFlow<Map<String, String>> = llm.troubles

    /** The file of the mind that has been chosen and waits until what is going on now is finished. */
    val waiting: StateFlow<String?> = llm.waiting.map { it?.name }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The minds whose file was damaged on its way to the phone, by its name: what to say about it. */
    val hurts: StateFlow<Map<String, String>> = settings.hurts.map { all -> all.mapValues { (_, wrong) -> "Το αρχείο του ${damaged(wrong.first, wrong.second)}" } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** How fast each mind is on this phone, by the name of its file. */
    val paces: StateFlow<Map<String, Tuning>> = settings.tunings.map { all -> all.mapNotNull { (name, text) -> Tuning.parse(text)?.takeIf { it.measured }?.let { name to it } }.toMap() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    init {
        // If the app came to a bad end with one of them, its row says so.
        viewModelScope.launch { llm.hopeless() }
    }

    /** The hearing model that is being tried right now. */
    val trying: StateFlow<Trying?> = tryout.running

    /** True while a conversation is being written down. A measurement next to it would say nothing, and a trial would have to wait. */
    val listening: StateFlow<Boolean> = combine(keepAlive.busy, tryout.running) { busy, trying -> busy && trying == null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), keepAlive.busy.value)

    /** What this phone measured about the active chat model. */
    val tuning: StateFlow<Tuning?> = settings.settings.map { it.chatModel }.flatMapLatest { name ->
        if (name == null) flowOf(null) else settings.observeTuning(name).map { it?.let(Tuning::parse) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val processor: StateFlow<String> = flowOf(Unit).map { runtime.cpuFeatures }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    val room: StateFlow<Room?> = combine(store.models, dialogues.dialogues) { models, _ ->
        Room(files.recordings.listFiles().orEmpty().sumOf { it.length() }, models.sumOf { it.sizeBytes }, files.models.usableSpace)
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Conversations that could be written down better than they are: a hearing model wrote them that hears worse than the one in use. */
    val dull: StateFlow<List<Long>> = combine(dialogues.dialogues, store.models, settings.settings, ears.all) { all, models, chosen, notes -> writtenWorse(all, models, chosen.language, notes) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** What this phone has found out about each hearing model, by the name of its file. */
    val notes: StateFlow<Map<String, EarNote>> = ears.all.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val again: StateFlow<Int> = dialogues.dialogues.map { all -> all.count { it.state == DialogueState.Again } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun hearAgain() {
        val ids = dull.value
        viewModelScope.launch { listener.again(ids) }
    }

    fun enough() {
        viewModelScope.launch { listener.enough() }
    }

    /** @return what to say at once, null when the page says it */
    fun add(uris: List<Uri>): String? = importer.add(uris)
    fun cancelImport() = importer.cancel()
    fun dismissImport() = importer.dismiss()

    /** A mind is opened at once, also when it is the one in use already: whoever touches it wants to see that it works. */
    fun activate(model: ModelFile) {
        app.launch {
            store.choose(model)
            if (model.kind == ModelKind.Chat) llm.open(model.file)
        }
    }

    fun listenAlong(model: ModelFile, listens: Boolean) {
        viewModelScope.launch { settings.setCouncil(model.name, listens) }
    }

    /** Opens it at once: whether it works on this phone is better known now than in the middle of a question. */
    fun thinkAlong(model: ModelFile, thinks: Boolean) {
        app.launch {
            settings.setMind(model.name, thinks)
            if (thinks) llm.open(model.file)
        }
    }

    fun setJudge(value: Boolean) {
        viewModelScope.launch { settings.setJudge(value) }
    }

    fun tryOut(model: ModelFile) {
        tryout.start(model)
    }

    /** Also when somebody leaves the page right after they have said so. */
    fun delete(model: ModelFile) {
        app.launch {
            if (model.kind == ModelKind.Chat) llm.letGo(model.file)
            store.delete(model)
            // The news of its arrival would say that it is here, and that its file in the downloads, now the only one, is not needed.
            if (importer.state.value?.let { it.error == null && it.model?.file == model.file } == true) importer.dismiss()
        }
    }

    fun setLanguage(code: String) {
        viewModelScope.launch { settings.setLanguage(code) }
    }

    fun setGpu(mode: GpuMode) {
        app.launch {
            settings.setGpu(mode)
            llm.reload()
        }
    }

    fun testGpu() = llm.testGpu()

    /** Forgets the measurements, so that they are taken again with the next question. */
    fun measureAgain() {
        app.launch {
            val name = settings.current().chatModel ?: return@launch
            llm.stop()
            settings.setTuning(name, null)
            settings.setSpares(name, false)
            if (llm.reload()) llm.testGpu()
        }
    }

    /** What has happened to the models here, for whoever is to find out why one of them does not work on a phone that they do not have. */
    suspend fun details(): String = withContext(Dispatchers.Default) {
        val all = store.models.first()
        val own = all.joinToString("\n") { "${if (it.active) "* " else "  "}${it.name}, ${it.sizeBytes} bytes" }
        val troubles = (llm.troubles.value.entries + settings.hurts.first().mapValues { (_, wrong) -> "λάθος ${wrong.first} από ${wrong.second} κομμάτια" }.entries).joinToString("\n") { "${it.key}: ${it.value}" }
        listOf(runtime.described(), "Ελεύθερος χώρος ${ModelStore.gigabytes(store.free)}", own, troubles, "Τελευταίο κλείσιμο: ${guard.lastEnd()}", journal.lines().joinToString("\n"))
            .filter { it.isNotBlank() }.joinToString("\n")
    }

    /** Good news that somebody has read on this page is not told once more on the next visit, and bad news not at the next start of the app. */
    override fun onCleared() {
        val news = importer.state.value
        if (news?.arrived == true && (news.model?.kind != ModelKind.Chat || llm.state.value is LlmState.Ready)) importer.dismiss() else if (news?.error != null) importer.read()
    }
}

package com.whisperlm.app.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.Settings
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.memory.Mnemosyne
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.llm.Opened
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelImporter
import com.whisperlm.app.processing.Processor
import com.whisperlm.app.processing.RecordingController
import com.whisperlm.app.processing.RecordingState
import com.whisperlm.app.processing.Stage
import com.whisperlm.app.processing.Tryout
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What is going on in the app, whatever screen is open. */
@HiltViewModel
class RootModel @Inject constructor(
    settings: AppSettings,
    private val controller: RecordingController,
    private val importer: ModelImporter,
    processor: Processor,
    mnemosyne: Mnemosyne,
    dialogues: DialogueRepository,
    llm: LlmEngine,
    tryout: Tryout,
) : ViewModel() {
    /** Null until they have been read. */
    val preferences: StateFlow<Settings?> = settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val recording: StateFlow<Boolean> = controller.state.map { it is RecordingState.Active }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Loudness of what is being recorded, 0 to 1. */
    val level: Flow<Float> = controller.state.map { (it as? RecordingState.Active)?.takeIf { active -> !active.paused }?.level ?: 0f }.distinctUntilChanged()

    /** How far the recording is that is being understood right now, or null. */
    val processing: StateFlow<Float?> = processor.progress.map { all -> all.values.filter { it.stage > Stage.NeedsModel }.maxOfOrNull { it.overall } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val thinking: StateFlow<Boolean> = mnemosyne.thinking.map { it != null }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** The language model computes on the graphics processor, which also draws the screens. */
    val graphicsBusy: Flow<Boolean> =
        combine(llm.answering, llm.testingGpu, llm.state) { answering, testing, state -> testing || answering && (state as? LlmState.Ready)?.model?.onGpu == true }.distinctUntilChanged()

    val saved: SharedFlow<Long> = controller.saved
    val understood: Flow<Dialogue> = processor.understood.mapNotNull { dialogues.observe(it).first() }

    /** Hearing models that had failed and work now. */
    val recovered: SharedFlow<ModelFile> = tryout.recovered

    /** What came of the mind that somebody has chosen last. */
    val opened: SharedFlow<Opened> = llm.opened

    /** That a model has not come in as it should, in a few words, and each time only once: a phone is folded and unfolded meanwhile. */
    val missed: Flow<String> = importer.state.mapNotNull { news -> news?.takeIf { it.brief.isNotEmpty() && it.round > told }?.also { told = it.round }?.brief }
    private var told = 0

    /** Conversations that are open; they stay the same while a phone is folded or unfolded. */
    val open = OpenDialogues(viewModelScope)

    private val requests = Channel<String>(Channel.BUFFERED)

    /** Places that notifications and other apps want to go to. */
    val goTo: Flow<String> = requests.receiveAsFlow()

    fun goTo(route: String) {
        requests.trySend(route)
    }

    fun import(uris: List<Uri>) = controller.import(uris)

    /** Files that are no recordings: models that somebody has touched in the list of the browser or in a folder of the phone. */
    fun bring(uris: List<Uri>) {
        importer.add(uris, lent = true)
    }

    override fun onCleared() = open.clear()
}

/** Keeps the models of open conversations, so that moving between one and two panes interrupts nothing. */
class OpenDialogues(private val scope: CoroutineScope) {
    private class Held(val store: ViewModelStore = ViewModelStore(), var users: Int = 0)

    private val held = HashMap<Long, Held>()
    private var moving: Job? = null

    fun enter(id: Long): ViewModelStore = held.getOrPut(id) { Held() }.also { it.users++ }.store

    fun leave(id: Long) {
        held[id]?.let { it.users-- }
        if (moving?.isActive != true) sweep()
    }

    /** The window changes its shape: whoever leaves now comes back in a moment. */
    fun move() {
        moving?.cancel()
        moving = scope.launch {
            delay(1_500)
            moving = null
            sweep()
        }
    }

    fun clear() {
        held.values.forEach { it.store.clear() }
        held.clear()
    }

    private fun sweep() {
        val gone = held.filterValues { it.users <= 0 }
        gone.forEach { (id, item) ->
            held -= id
            item.store.clear()
        }
    }
}

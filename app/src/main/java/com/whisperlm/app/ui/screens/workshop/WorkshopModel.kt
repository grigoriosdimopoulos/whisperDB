package com.whisperlm.app.ui.screens.workshop

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.GpuMode
import com.whisperlm.app.core.settings.Settings
import com.whisperlm.app.data.DialogueRepository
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
import com.whisperlm.app.processing.KeepAlive
import com.whisperlm.app.processing.Processor
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** How much room everything takes, in bytes. */
data class Room(val recordings: Long, val models: Long, val free: Long)

@HiltViewModel
class WorkshopModel @Inject constructor(
    private val store: ModelStore,
    private val importer: ModelImporter,
    private val settings: AppSettings,
    private val llm: LlmEngine,
    private val listener: Processor,
    keepAlive: KeepAlive,
    dialogues: DialogueRepository,
    files: AppFiles,
    runtime: NativeRuntime,
) : ViewModel() {
    val models: StateFlow<List<ModelFile>?> = store.models.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val importing: StateFlow<ModelImport?> = importer.state
    val preferences: StateFlow<Settings?> = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val engine: StateFlow<LlmState> = llm.state
    val testingGpu: StateFlow<Boolean> = llm.testingGpu

    /** True while a conversation is being written down. A measurement next to it would say nothing. */
    val listening: StateFlow<Boolean> = keepAlive.busy

    /** What this phone measured about the active chat model. */
    val tuning: StateFlow<Tuning?> = settings.settings.map { it.chatModel }.flatMapLatest { name ->
        if (name == null) flowOf(null) else settings.observeTuning(name).map { it?.let(Tuning::parse) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val processor: StateFlow<String> = flowOf(Unit).map { runtime.cpuFeatures }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    val room: StateFlow<Room?> = combine(store.models, dialogues.dialogues) { models, _ ->
        Room(files.recordings.listFiles().orEmpty().sumOf { it.length() }, models.sumOf { it.sizeBytes }, files.models.usableSpace)
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Conversations that could be written down better than they are. */
    val dull: StateFlow<List<Long>> = combine(dialogues.dialogues, store.models) { all, models ->
        if (models.none { it.kind == ModelKind.Speech && it.active && it.sharp }) return@combine emptyList()
        all.filter { it.state == DialogueState.Ready && it.audioFile != null && !ModelStore.wasSharp(it.ear) }.map { it.id }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val again: StateFlow<Int> = dialogues.dialogues.map { all -> all.count { it.state == DialogueState.Again } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun hearAgain() {
        val ids = dull.value
        viewModelScope.launch { listener.again(ids) }
    }

    fun enough() {
        viewModelScope.launch { listener.enough() }
    }

    fun add(uris: List<Uri>) = importer.add(uris)
    fun cancelImport() = importer.cancel()
    fun dismissImport() = importer.dismiss()

    fun activate(model: ModelFile) {
        if (model.active) return
        viewModelScope.launch {
            store.activate(model.kind, model.name)
            if (model.kind == ModelKind.Chat) llm.reload()
        }
    }

    fun delete(model: ModelFile) {
        viewModelScope.launch {
            // Nothing may still be reading from the file.
            if (model.kind == ModelKind.Chat && model.active) {
                llm.stop()
                llm.sleep()
            }
            store.delete(model)
        }
    }

    fun setLanguage(code: String) {
        viewModelScope.launch { settings.setLanguage(code) }
    }

    fun setGpu(mode: GpuMode) {
        viewModelScope.launch {
            settings.setGpu(mode)
            llm.reload()
        }
    }

    fun testGpu() = llm.testGpu()

    /** Forgets the measurements, so that they are taken again with the next question. */
    fun measureAgain() {
        viewModelScope.launch {
            val name = settings.current().chatModel ?: return@launch
            llm.stop()
            settings.setTuning(name, null)
            if (llm.reload()) llm.testGpu()
        }
    }
}

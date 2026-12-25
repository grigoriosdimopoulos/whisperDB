package com.whisperlm.app.ui.screens.hearing

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.processing.ImportState
import com.whisperlm.app.processing.Processor
import com.whisperlm.app.processing.Progress
import com.whisperlm.app.processing.RecordingController
import com.whisperlm.app.processing.RecordingState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** A conversation that is still being understood. */
data class Forming(val dialogue: Dialogue, val progress: Progress?)

@HiltViewModel
class HearingModel @Inject constructor(
    private val controller: RecordingController,
    processor: Processor,
    dialogues: DialogueRepository,
    models: ModelStore,
) : ViewModel() {
    val recording: StateFlow<RecordingState> = controller.state
    val importing: StateFlow<ImportState?> = controller.importing
    val saved: SharedFlow<Long> = controller.saved

    val forming: StateFlow<List<Forming>> = combine(dialogues.dialogues, processor.progress) { all, progress ->
        all.filter { it.state == DialogueState.Waiting }.map { Forming(it, progress[it.id]) }.sortedByDescending { it.progress?.stage?.ordinal ?: -1 }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val hasSpeechModel: StateFlow<Boolean?> = models.models.map<_, Boolean?> { list -> list.any { it.kind == ModelKind.Speech && it.active } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun start() = controller.start()
    fun togglePause() = controller.togglePause()
    fun stop() = controller.stop()
    fun discard() = controller.discard()
    fun import(uris: List<Uri>) = controller.import(uris)
    fun dismissError() {
        controller.dismissError()
        controller.dismissImportError()
    }
}

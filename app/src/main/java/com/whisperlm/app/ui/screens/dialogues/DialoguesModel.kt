package com.whisperlm.app.ui.screens.dialogues

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.memory.Found
import com.whisperlm.app.memory.Search
import com.whisperlm.app.processing.Processor
import com.whisperlm.app.processing.Progress
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class DialoguesModel @Inject constructor(private val repository: DialogueRepository, private val processor: Processor) : ViewModel() {
    val typed = MutableStateFlow("")

    private val search = repository.memory.map(::Search)

    /** Null while loading. */
    val found: StateFlow<List<Found>?> = combine(repository.dialogues, search, typed.debounce { if (it.isEmpty()) 0L else 160L }) { all, search, text -> search.find(text, all) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val all: StateFlow<List<Dialogue>> = repository.dialogues.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val progress: StateFlow<Map<Long, Progress>> = processor.progress

    /** Conversations that are dissolving right now. */
    private val _fading = MutableStateFlow<Set<Long>>(emptySet())
    val fading: StateFlow<Set<Long>> = _fading

    fun type(text: String) {
        typed.value = text
    }

    fun forget(id: Long) {
        viewModelScope.launch {
            _fading.update { it + id }
            withContext(NonCancellable) {
                delay(FADE_MS)
                processor.cancel(id)
                repository.delete(id)
                _fading.update { it - id }
            }
        }
    }

    companion object {
        const val FADE_MS = 420L
    }
}

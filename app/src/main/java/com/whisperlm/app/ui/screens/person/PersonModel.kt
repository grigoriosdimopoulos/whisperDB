package com.whisperlm.app.ui.screens.person

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.data.PeopleRepository
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.Person
import com.whisperlm.app.memory.Mnemosyne
import com.whisperlm.app.processing.LearningState
import com.whisperlm.app.processing.VoiceLearner
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = PersonModel.Factory::class)
class PersonModel @AssistedInject constructor(
    @Assisted private val id: Long,
    private val people: PeopleRepository,
    dialogues: DialogueRepository,
    private val learner: VoiceLearner,
    private val mnemosyne: Mnemosyne,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(id: Long): PersonModel
    }

    val person: StateFlow<Person?> = people.observe(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val dialogues: StateFlow<List<Dialogue>> = dialogues.dialogues.map { all -> all.filter { d -> d.speakers.any { it.personId == id } } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val learning: StateFlow<LearningState> = learner.state

    private var learningJob: Job? = null

    fun save(person: Person) {
        viewModelScope.launch { people.save(person) }
    }

    fun setPhoto(uri: Uri, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                people.setPhoto(id, uri)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onError("Αυτή η εικόνα δεν ανοίγει")
            }
        }
    }

    fun removePhoto() {
        viewModelScope.launch { person.value?.let { people.save(it.copy(photoPath = null)) } }
    }

    fun learnVoice() {
        learningJob = viewModelScope.launch { learner.learn(id) }
    }

    fun finishLearning() = learner.finish()

    fun stopLearning() {
        learningJob?.cancel()
        learner.reset()
    }

    fun forgetVoice() {
        viewModelScope.launch { people.forgetVoice(id) }
    }

    fun ask() {
        person.value?.let { mnemosyne.ask("${it.name}: τι είπε τελευταία;") }
    }

    fun forget(onGone: () -> Unit) {
        viewModelScope.launch {
            people.delete(id)
            onGone()
        }
    }
}

package com.whisperlm.app.ui.screens.self

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.BrainQuality
import com.whisperlm.app.core.settings.Settings
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.data.PeopleRepository
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.Person
import com.whisperlm.app.memory.MemoryLine
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.processing.LearningState
import com.whisperlm.app.processing.VoiceLearner
import com.whisperlm.app.ui.components.Format
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** How much is remembered. */
data class Statistics(
    val dialogues: Int = 0,
    val people: Int = 0,
    val heardMs: Long = 0,
    val words: Long = 0,
    /** Milliseconds heard on each of the last days, today last. */
    val days: List<Long> = List(DAYS) { 0L },
) {
    /** The same as heights: square roots, so that a short talk is still seen next to a long day. */
    val heights: List<Float> get() = days.max().coerceAtLeast(1).let { most -> days.map { if (it == 0L) 0f else sqrt(it / most.toFloat()).coerceAtLeast(0.18f) } }

    companion object {
        const val DAYS = 28

        fun of(dialogues: List<Dialogue>, lines: List<MemoryLine>, people: List<Person>, today: LocalDate = LocalDate.now()): Statistics {
            val first = today.toEpochDay() - DAYS + 1
            val days = LongArray(DAYS)
            for (dialogue in dialogues) {
                val day = Format.dayKey(dialogue.recordedAt) - first
                if (day in 0 until DAYS) days[day.toInt()] += dialogue.durationMs
            }
            return Statistics(
                dialogues.size, people.count { !it.isSelf }, dialogues.sumOf { it.durationMs }, lines.sumOf { line -> line.text.count { it == ' ' } + 1L }, days.toList(),
            )
        }
    }
}

@HiltViewModel
class SelfModel @Inject constructor(
    private val people: PeopleRepository,
    dialogues: DialogueRepository,
    private val settings: AppSettings,
    models: ModelStore,
    private val learner: VoiceLearner,
) : ViewModel() {
    val self: StateFlow<Person?> = people.self.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val preferences: StateFlow<Settings?> = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val models: StateFlow<List<ModelFile>?> = models.models.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val learning: StateFlow<LearningState> = learner.state

    val statistics: StateFlow<Statistics?> = combine(dialogues.dialogues, dialogues.memory, people.people) { d, m, p -> Statistics.of(d, m, p) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private var learningJob: Job? = null

    fun save(person: Person) {
        viewModelScope.launch { if (person.id == 0L) people.saveSelf(person.name).also { people.save(person.copy(id = it, isSelf = true)) } else people.save(person) }
    }

    fun setPhoto(uri: Uri, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                self.value?.let { people.setPhoto(it.id, uri) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onError("Αυτή η εικόνα δεν ανοίγει")
            }
        }
    }

    fun setBrain(quality: BrainQuality) {
        viewModelScope.launch { settings.setBrain(quality) }
    }

    fun setHaptics(on: Boolean) {
        viewModelScope.launch { settings.setHaptics(on) }
    }

    fun learnVoice() {
        val id = self.value?.id ?: return
        learningJob = viewModelScope.launch { learner.learn(id) }
    }

    fun finishLearning() = learner.finish()

    fun stopLearning() {
        learningJob?.cancel()
        learner.reset()
    }

    fun forgetVoice() {
        viewModelScope.launch { self.value?.let { people.forgetVoice(it.id) } }
    }
}

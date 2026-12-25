package com.whisperlm.app.processing

import android.content.Context
import com.whisperlm.app.core.audio.Recorder
import com.whisperlm.app.data.PeopleRepository
import com.whisperlm.app.ml.speaker.SpeakerEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

sealed interface LearningState {
    data object Idle : LearningState
    data class Listening(val fraction: Float, val level: Float) : LearningState
    data object Learning : LearningState
    data object Done : LearningState
    data class Failed(val reason: String) : LearningState
}

/** Learns how somebody sounds from a few seconds of speech. The recording itself is not kept. */
class VoiceLearner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val controller: RecordingController,
    private val speakers: SpeakerEngine,
    private val people: PeopleRepository,
) {
    private val _state = MutableStateFlow<LearningState>(LearningState.Idle)
    val state: StateFlow<LearningState> = _state

    @Volatile private var enough = false

    /** Listens for up to [LENGTH_MS]. The permission for the microphone must have been given. */
    suspend fun learn(personId: Long) {
        if (controller.state.value is RecordingState.Active) {
            _state.value = LearningState.Failed("Τώρα ηχογραφώ μια συνομιλία. Σταμάτησέ την πρώτα.")
            return
        }
        enough = false
        val file = File.createTempFile("voice", ".wav", context.cacheDir)
        val recorder = Recorder(file)
        try {
            _state.value = LearningState.Listening(0f, 0f)
            withContext(Dispatchers.IO) { recorder.start() }
            while (recorder.isRunning && !enough && recorder.elapsedMs.value < LENGTH_MS) {
                if (recorder.cutOff.value) {
                    _state.value = LearningState.Failed("Δεν φτάνει ήχος από το μικρόφωνο. Μήπως γίνεται κλήση ή το έχεις κλειστό;")
                    return
                }
                _state.value = LearningState.Listening(recorder.elapsedMs.value / LENGTH_MS.toFloat(), recorder.level.value)
                delay(40)
            }
            _state.value = LearningState.Learning
            withContext(Dispatchers.IO) { recorder.stop() }
            if (recorder.failure != null) throw IllegalStateException("Το μικρόφωνο σταμάτησε να απαντά.")
            val print = speakers.voicePrint(file)
            if (print == null || print.speechMs < ENOUGH_SPEECH_MS) {
                _state.value = LearningState.Failed("Δεν άκουσα αρκετή ομιλία. Μίλα λίγο πιο κοντά στο κινητό.")
                return
            }
            people.enroll(personId, print)
            _state.value = LearningState.Done
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.value = LearningState.Failed("Το μικρόφωνο δεν είναι διαθέσιμο. Μήπως το χρησιμοποιεί άλλη εφαρμογή;")
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                recorder.stop()
                file.delete()
            }
        }
    }

    /** The person has said enough. */
    fun finish() {
        enough = true
    }

    fun reset() {
        _state.value = LearningState.Idle
    }

    companion object {
        const val LENGTH_MS = 14_000L
        private const val ENOUGH_SPEECH_MS = 2_500L
    }
}

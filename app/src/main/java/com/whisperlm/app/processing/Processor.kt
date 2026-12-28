package com.whisperlm.app.processing

import android.app.ActivityManager
import android.content.Context
import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.CrashGuard
import com.whisperlm.app.core.Notifications
import com.whisperlm.app.core.di.AppScope
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.inWords
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.data.PeopleRepository
import com.whisperlm.app.data.ProcessedDialogue
import com.whisperlm.app.data.ProcessedLine
import com.whisperlm.app.data.ProcessedVoice
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.speaker.Diarization
import com.whisperlm.app.ml.speaker.SpeakerEngine
import com.whisperlm.app.ml.speaker.VoiceMatcher
import com.whisperlm.app.ml.whisper.Transcript
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.WhisperEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Stage {
    Queued,
    /** There is no hearing model yet; continues by itself as soon as there is one. */
    NeedsModel,
    /** Telling the voices apart. */
    Voices,
    /** Writing down what they say. */
    Words,
    Storing,
}

/** How far the work on one recording is, with the lines understood so far. */
data class Progress(
    val stage: Stage,
    val fraction: Float = 0f,
    val lines: List<ProcessedLine> = emptyList(),
    val voices: Int = 0,
    /** Not a word was understood, and all of the recording is being listened to once more. */
    val again: Boolean = false,
) {
    /** Progress over all stages: writing down takes much longer than telling voices apart. */
    val overall: Float
        get() = when (stage) {
            Stage.Queued, Stage.NeedsModel -> 0f
            Stage.Voices -> 0.2f * fraction
            Stage.Words -> 0.2f + 0.78f * fraction
            Stage.Storing -> 1f
        }
}

/** Works through the recordings that nobody has listened to yet, one at a time, whatever screen is open. */
@Singleton
class Processor @Inject constructor(
    @ApplicationContext private val context: Context,
    @AppScope private val scope: CoroutineScope,
    private val dialogues: DialogueRepository,
    private val people: PeopleRepository,
    private val models: ModelStore,
    private val settings: AppSettings,
    private val files: AppFiles,
    private val whisper: WhisperEngine,
    private val speakers: SpeakerEngine,
    private val llm: LlmEngine,
    private val keepAlive: KeepAlive,
    private val guard: CrashGuard,
    private val notifications: Notifications,
) {
    private val _progress = MutableStateFlow<Map<Long, Progress>>(emptyMap())
    val progress: StateFlow<Map<Long, Progress>> = _progress

    /** What went wrong with a recording since the app started. */
    private val _errors = MutableStateFlow<Map<Long, String>>(emptyMap())
    val errors: StateFlow<Map<Long, String>> = _errors

    /** Conversations that have just been understood. */
    private val _understood = MutableSharedFlow<Long>(extraBufferCapacity = 8)
    val understood: SharedFlow<Long> = _understood

    /** Holds at most one wake-up call; one that arrives while we work is answered afterwards. */
    private val bell = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var current: Pair<Long, Job>? = null

    /** Recordings somebody is deleting right now. */
    private val abandoned: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** Picks up what was left over from last time and waits for a hearing model. */
    fun start() {
        scope.launch { for (ring in bell) work() }
        scope.launch {
            models.models.map { list -> list.firstOrNull { it.kind == ModelKind.Speech && it.active }?.file }
                .distinctUntilChanged().collect { wake() }
        }
    }

    fun wake() {
        bell.trySend(Unit)
    }

    /** Listens to recordings again, for example with a better model. */
    suspend fun again(ids: List<Long>) {
        abandoned -= ids.toSet()
        _errors.update { it - ids.toSet() }
        dialogues.hearAgain(ids)
        wake()
    }

    /** Leaves the recordings as they are that were to be listened to again. */
    suspend fun enough() {
        val left = dialogues.leaveAsTheyAre()
        current?.takeIf { it.first in left }?.second?.cancel()
        _progress.update { it - left }
    }

    /** Lets go of a dialogue that is being deleted. What still runs for it ends at the next opportunity and is not stored. */
    fun cancel(id: Long) {
        abandoned += id
        current?.takeIf { it.first == id }?.second?.cancel()
        _progress.update { it - id }
        _errors.update { it - id }
    }

    private suspend fun work() {
        val next = suspend { dialogues.waiting().filter { it !in abandoned } }
        if (next().isNotEmpty() && hearingModelReady(next())) {
            keepAlive.whileWorking {
                while (true) {
                    val waiting = next()
                    val id = waiting.firstOrNull() ?: break
                    if (!hearingModelReady(waiting)) return@whileWorking
                    _progress.value = waiting.associateWith { Progress(Stage.Queued) }
                    val job = scope.launch(start = CoroutineStart.LAZY) { process(id) }
                    current = id to job
                    job.join()
                    current = null
                }
                _progress.value = emptyMap()
            }
            whisper.unload()
        }
    }

    private suspend fun hearingModelReady(waiting: List<Long>): Boolean {
        if (models.active(ModelKind.Speech) != null) return true
        _progress.value = waiting.associateWith { Progress(Stage.NeedsModel) }
        return false
    }

    private suspend fun process(id: Long) {
        val dialogue = dialogues.get(id) ?: return
        val job = currentCoroutineContext().job
        try {
            if (guard.begin(CrashGuard.Work.Listening, "$id") >= CrashGuard.ENOUGH) {
                throw Complaint("Η εφαρμογή έκλεισε απότομα δύο φορές πάνω σε αυτή τη συνομιλία. Ίσως το μοντέλο ακοής είναι μεγάλο για αυτό το κινητό: διάλεξε ένα μικρότερο και δοκίμασε ξανά.")
            }
            val audio = files.recording(dialogue.audioFile ?: throw Complaint("Η ηχογράφηση λείπει."))
            if (!audio.exists()) throw Complaint("Η ηχογράφηση λείπει.")
            // The chat model and whisper together may not fit into the memory of a small phone.
            if (memoryIsTight()) llm.sleep()

            // Voices first: that is quick, and then every line appears with its speaker.
            report(id, Progress(Stage.Voices))
            val diarization = try {
                speakers.diarize(audio) { report(id, Progress(Stage.Voices, it)) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Better a transcript without speakers than no transcript.
                Diarization(emptyList(), emptyList())
            }

            var soFar = Progress(Stage.Words, voices = diarization.voices.size)
            report(id, soFar)
            val transcript = whisper.transcribe(
                audio, settings.current().language, people.names(),
                object : WhisperEngine.Listener {
                    override fun onProgress(fraction: Float) {
                        soFar = soFar.copy(fraction = fraction)
                        report(id, soFar)
                        // Somebody is waiting for an answer, and nobody for this: leave them the processor.
                        while (llm.answering.value && job.isActive) Thread.sleep(40)
                    }

                    override fun onSegment(segment: TranscriptSegment) {
                        soFar = soFar.copy(lines = soFar.lines + Aligner.align(listOf(segment), diarization.turns))
                        report(id, soFar)
                    }

                    override fun onAgain() {
                        soFar = soFar.copy(fraction = 0f, again = true)
                        report(id, soFar)
                    }
                },
            )
            val lines = Aligner.align(transcript.segments, diarization.turns)
            report(id, Progress(Stage.Storing, 1f, lines, diarization.voices.size))
            withContext(NonCancellable) {
                if (store(id, transcript, lines, diarization)) {
                    _understood.emit(id)
                    notifications.understood(id, dialogue.title, words = lines.isNotEmpty())
                } else if (id !in abandoned) {
                    // It had a text, and this time not a word came out. The text stays.
                    _errors.update { it + (id to NOT_A_WORD) }
                    notifications.understood(id, dialogue.title, words = false, kept = true)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (id in abandoned) return
            _errors.update { it + (id to e.inWords("Κάτι πήγε στραβά.")) }
            dialogues.markFailed(id)
        } finally {
            guard.end(CrashGuard.Work.Listening)
            _progress.update { it - id }
        }
    }

    /** False when nothing was stored, because a text would have been replaced by nothing. */
    private suspend fun store(id: Long, transcript: Transcript, lines: List<ProcessedLine>, diarization: Diarization): Boolean {
        val speakingMs = lines.groupBy { it.speaker }.mapValues { (_, own) -> own.sumOf { it.endMs - it.startMs } }
        // Voices that said nothing we could write down are of no use to anyone.
        val present = speakingMs.keys.sorted()
        val matches = VoiceMatcher.match(diarization.voices.map { it.vector }, people.knownVoices())
        val voices = present.mapIndexed { index, original ->
            val print = diarization.voices.getOrNull(original)
            ProcessedVoice(
                index = index,
                print = print,
                speechMs = maxOf(print?.speechMs ?: 0, speakingMs.getValue(original)),
                personId = matches.getOrNull(original)?.takeIf { it.certain }?.personId,
            )
        }
        val renumbered = lines.map { ProcessedLine(present.indexOf(it.speaker), it.startMs, it.endMs, it.text, it.words) }
        return dialogues.saveResult(id, ProcessedDialogue(transcript.language, renumbered, voices, transcript.ear, transcript.heard))
    }

    private fun memoryIsTight(): Boolean {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return info.lowMemory || info.availMem < 3L shl 30
    }

    private fun report(id: Long, progress: Progress) = _progress.update { if (id in abandoned) it else it + (id to progress) }

    companion object {
        /** Among the [errors]: a second hearing that ran to its end and found no words. The text from before was kept. */
        const val NOT_A_WORD = "Αυτή τη φορά δεν ξεχώρισα λόγια."
    }
}

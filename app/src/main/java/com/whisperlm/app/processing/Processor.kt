package com.whisperlm.app.processing

import android.content.Context
import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.CrashGuard
import com.whisperlm.app.core.Notifications
import com.whisperlm.app.core.WorkClock
import com.whisperlm.app.core.database.DialogueEntity
import com.whisperlm.app.core.di.AppScope
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.inWords
import com.whisperlm.app.core.memoryIsTight
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.data.PeopleRepository
import com.whisperlm.app.data.ProcessedDialogue
import com.whisperlm.app.data.ProcessedLine
import com.whisperlm.app.data.ProcessedVoice
import com.whisperlm.app.domain.Trial
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.ml.speaker.Diarization
import com.whisperlm.app.ml.speaker.SpeakerEngine
import com.whisperlm.app.ml.speaker.VoiceMatcher
import com.whisperlm.app.ml.whisper.NoModelException
import com.whisperlm.app.ml.whisper.Transcript
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.WhisperEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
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
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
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
    /** What the hearing model is called that listened before this one and gave nothing, and [ear] what this one is called. */
    val after: String? = null,
    val ear: String? = null,
    /** What the hearing model is called that was not asked, because it does not work on this phone: [ear] listens in its place. */
    val instead: String? = null,
    /** The hearing model is being tried with words that the app knows: because it has written nothing, or, when it is [untried], before it is given the recording at all. */
    val trying: Boolean = false,
    val untried: Boolean = false,
    /** What the hearing model is called that listens along now, because the one that wrote the text was not sure of all of it. */
    val along: String? = null,
    /** The brain is saying what makes sense where they were not sure. */
    val judging: Boolean = false,
    /** The part of the work with the words that this [fraction] is of, from 0 to 1: more than one model may go through the recording. */
    val from: Float = 0f,
    val until: Float = 1f,
) {
    /** Progress over all stages: writing down takes much longer than telling voices apart. */
    val overall: Float
        get() = when (stage) {
            Stage.Queued, Stage.NeedsModel -> 0f
            Stage.Voices -> 0.2f * fraction
            Stage.Words -> 0.2f + 0.78f * (from + (until - from) * fraction)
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
    private val notes: EarNotes,
    private val files: AppFiles,
    private val whisper: WhisperEngine,
    private val tryout: Tryout,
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

    /** To be listened to again by whatever hearing model comes: there was none in use when somebody asked for it. */
    private val open: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** Picks up what was left over from last time and waits for a hearing model. */
    fun start() {
        scope.launch { for (ring in bell) work() }
        scope.launch {
            var before = false
            // A file that is brought once more is another one, whatever its name: the first may have been damaged.
            models.models.map { list -> list.firstOrNull { it.kind == ModelKind.Speech && it.active } }.distinctUntilChangedBy { it?.run { file to file.lastModified() } }.collect { model ->
                // Whoever chooses one again that has just failed its trial wants it tried once more.
                if (model != null) tryout.afresh(model)
                if (before && model != null) {
                    spare(model)
                    // The model may have been what was wrong.
                    val another = dialogues.retryFailed()
                    _errors.update { it - another }
                }
                before = true
                wake()
            }
        }
        // The one in use works now, and had not: that may have been what was wrong.
        scope.launch {
            tryout.recovered.collect { model ->
                if (!model.active) return@collect
                val another = dialogues.retryFailed()
                _errors.update { it - another }
                wake()
            }
        }
    }

    /**
     * Another hearing model has taken over. What waits to be listened to again was meant for the one before it:
     * a text stays as it is when the newcomer hears no better than the model that wrote it, or the work of hours
     * would end in nothing better, or in something worse. What is being written down right now is finished by
     * the model that has begun it; one of which only the voices are being told apart would go to the newcomer.
     */
    private suspend fun spare(newcomer: ModelFile) {
        val writing = current?.first?.takeIf { (_progress.value[it]?.stage ?: Stage.Queued) >= Stage.Words }
        val spoken = settings.current().language
        val left = dialogues.leaveAsTheyAre(except = writing) { !Recommended.betters(newcomer, it.ear, it.language, spoken, equal = it.id in open) }
        open.clear()
        current?.takeIf { it.first in left }?.second?.cancel()
        _progress.update { it - left }
    }

    fun wake() {
        bell.trySend(Unit)
    }

    /** Listens to recordings again, for example with a better model. */
    suspend fun again(ids: List<Long>) {
        abandoned -= ids.toSet()
        _errors.update { it - ids.toSet() }
        if (models.active(ModelKind.Speech) == null) open += ids
        dialogues.hearAgain(ids)
        wake()
    }

    /** Leaves the recordings as they are that were to be listened to again. */
    suspend fun enough() {
        val left = dialogues.leaveAsTheyAre()
        open -= left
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
            // A model that failed its trial some time ago may work by now. One that fails in this round is not tried for every conversation of it.
            tryout.afresh()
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
        // Somebody may have taken it back since it was seen waiting.
        if (dialogue.state != DialogueEntity.STATE_WAITING && dialogue.state != DialogueEntity.STATE_AGAIN) return
        val job = currentCoroutineContext().job
        // The hearing models that are asked to listen, with the times of their files.
        var asked: Map<String, Long>? = null
        try {
            // What a trial did to the app the last time is known before anybody is asked to listen.
            tryout.settled()
            val deaths = guard.begin(CrashGuard.Work.Listening, "$id")
            // The hearing model that was at work on it when the app came to its end, if it was one.
            val last = guard.diedOf(CrashGuard.Work.Hearing)
            if (deaths > CrashGuard.ENOUGH || deaths == CrashGuard.ENOUGH && !tooMuch(last)) {
                throw Complaint("Η εφαρμογή έκλεισε απότομα δύο φορές πάνω σε αυτή τη συνομιλία. Ίσως το μοντέλο ακοής είναι μεγάλο για αυτό το κινητό: διάλεξε ένα μικρότερο, και θα την ακούσω ξανά.")
            }
            val audio = files.recording(dialogue.audioFile ?: throw Complaint("Η ηχογράφηση λείπει."))
            if (!audio.exists()) throw Complaint("Η ηχογράφηση λείπει.")
            if (context.memoryIsTight()) llm.sleep()

            // Voices first: that is quick, and then every line appears with its speaker.
            report(id, Progress(Stage.Voices))
            // How long that took is told with the text; a try that failed told no voices apart.
            val clock = WorkClock()
            // Somebody is waiting for an answer, and nobody for this: leave them the processor.
            fun giveWay() {
                while (llm.answering.value && job.isActive) Thread.sleep(40)
            }
            fun telling(from: Float, until: Float, voices: Int = 0) = { fraction: Float ->
                clock.pause()
                report(id, Progress(Stage.Voices, from + (until - from) * fraction, voices = voices))
                giveWay()
                clock.resume()
            }
            val diarization = try {
                speakers.diarize(audio, telling(0f, 0.3f))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Better a transcript without speakers than no transcript.
                Diarization.NONE
            }
            // Of several people each one is listened to alone, also where they talk at the same time. If the app has come to a
            // bad end over this conversation before, that may have been what was too much.
            val tracks = if (diarization.voices.size < 2) null else try {
                speakers.takeApart(audio, diarization, files.tracks, split = deaths == 0, telling(0.3f, 1f, diarization.voices.size)).takeIf { it.pieces.isNotEmpty() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // All of them together, then. There may be no room for the file.
                null
            }
            clock.pause()
            val voicesMs = if (diarization === Diarization.NONE) 0 else clock.ms
            val sound = if (tracks != null) files.tracks else audio
            val pieces = tracks?.pieces.orEmpty().flatMap { listOf(it.begin, it.end) }.toLongArray()
            fun lines(segments: List<TranscriptSegment>) = if (tracks != null) Aligner.align(segments, tracks) else Aligner.align(segments, diarization.turns)

            var soFar = Progress(Stage.Words, voices = diarization.voices.size)
            val language = settings.current().language
            val names = people.names()
            fun moved(fraction: Float) {
                soFar = soFar.copy(fraction = fraction)
                report(id, soFar)
                giveWay()
            }
            val listener = object : WhisperEngine.Listener {
                override fun onProgress(fraction: Float) = moved(fraction)

                override fun onSegment(segment: TranscriptSegment) {
                    soFar = soFar.copy(lines = (soFar.lines + lines(listOf(segment))).sortedBy { it.startMs })
                    report(id, soFar)
                }

                override fun onAgain() {
                    soFar = soFar.copy(fraction = 0f, again = true)
                    report(id, soFar)
                }
            }
            val (ears, alone) = whoListens(dialogue)
            // Whoever listens along, and the brain, are asked when there is a text, and only where it is in doubt. If the
            // app has come to a bad end over this conversation before, one model has to do: they may have been too much.
            val together = deaths == 0
            val judge = together && settings.current().judges && models.active(ModelKind.Chat) != null
            val listeners = 1 + if (together) along(ears.first()).size else 0
            // The brain only reads, and only the pieces that are in doubt.
            val share = (if (judge) 0.9f else 1f) / listeners
            // What comes of it is said of the files that are there now. One that goes in the meantime, or gives its name to another file, is not judged by it.
            val stamps = ears.associate { it.name to it.file.lastModified() }
            asked = stamps
            // One that has given nothing has nothing to say about what the next one wrote.
            val listened = HashSet<String>()
            fun gone(ear: ModelFile) = ear.file.lastModified() != stamps[ear.name]
            // From here on it is being written down, also while a model is passed over that nobody tries: [spare] leaves it to those that were asked.
            report(id, soFar)
            val written = Relay(
                listen = { ear, after, instead ->
                    if (!ear.file.exists()) throw NoModelException(GONE)
                    soFar = Progress(
                        Stage.Words, voices = diarization.voices.size, after = after?.let { Recommended.title(it) }, ear = Recommended.title(ear),
                        instead = instead?.let { Recommended.title(it) }, until = share,
                    )
                    report(id, soFar)
                    listened += ear.name
                    var heard: Transcript? = null
                    while (heard == null) {
                        try {
                            heard = tryout.alone {
                                guard.begin(CrashGuard.Work.Hearing, ear.name)
                                whisper.transcribe(sound, language, names, listener, ear.file, doubts = judge || listeners > 1, pieces = pieces)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (gone(ear)) throw NoModelException(GONE)
                            if (e !is Complaint || !tryout.brokeOff(ear, e)) throw e
                            // From the start again, in its other way.
                            soFar = soFar.copy(fraction = 0f, lines = emptyList())
                            report(id, soFar)
                        } finally {
                            guard.end(CrashGuard.Work.Hearing)
                        }
                    }
                    val transcript = heard
                    // The silence of a file that is not there any more says nothing about the one that is.
                    if (transcript.segments.isEmpty() && gone(ear)) throw NoModelException(GONE)
                    // The tracks may be shorter than the recording, or longer.
                    if (tracks == null) transcript else transcript.copy(heard = transcript.heard?.copy(totalMs = dialogue.durationMs))
                },
                trial = { ear, before ->
                    if (!ear.file.exists()) throw NoModelException(GONE)
                    val noted = notes.of(ear.name).trial
                    when {
                        // One that has worked is not tried again, and one that has brought the whole app down, or took minutes over it, had better not be.
                        noted != null && (!noted.failed(ear.sharp) || noted.tooMuch) -> noted
                        // It failed a moment ago, for a conversation before this one, and nothing has changed since.
                        noted != null && tryout.justFailed(ear) -> noted
                        // A small Whisper knows too little Greek for the words of a trial to show anything. It is asked for one
                        // only where a note says that it did not work: it may have been another file then, or another day.
                        !ear.sharp && noted == null -> null
                        // What it has written on this phone speaks for it, until it gives nothing.
                        before && noted == null && dialogues.hasTextBy(ear.name) -> null
                        else -> {
                            report(id, if (before) Progress(Stage.Words, voices = diarization.voices.size, ear = Recommended.title(ear), trying = true, untried = true) else soFar.copy(trying = true))
                            val trial = try {
                                tryout.of(ear, again = false)
                            } catch (_: IOException) {
                                // The recording of the trial could not be unpacked. Nobody can tell then.
                                null
                            }
                            if (gone(ear)) throw NoModelException(GONE)
                            trial
                        }
                    }
                },
                retire = { ear, trial -> if (!gone(ear)) tryout.retire(ear, trial) },
            ).run(ears, alone)
            val company = if (listeners > 1 && written.unsure) ears.firstOrNull { it.name == written.ear }?.let { along(it) }.orEmpty().filter { it.name !in listened } else emptyList()
            val others = ArrayList<Transcript>()
            val witnesses = company.mapIndexedNotNull { i, ear ->
                soFar = Progress(Stage.Words, 0f, soFar.lines, soFar.voices, ear = soFar.ear, along = Recommended.title(ear), from = (i + 1) * share, until = (i + 2) * share)
                report(id, soFar)
                try {
                    val heard = tryout.alone {
                        guard.begin(CrashGuard.Work.Hearing, ear.name)
                        whisper.transcribe(sound, language, names, object : WhisperEngine.Listener {
                            override fun onProgress(fraction: Float) = moved(fraction)
                            override fun onSegment(segment: TranscriptSegment) = Unit
                        }, ear.file, pieces = pieces)
                    }
                    others += heard
                    Witness(heard.segments.flatMap { it.words }, if (ear.sharp) Council.SHARP_SAY else Council.WHISPER_SAY)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The text is there already. It does without this one.
                    null
                } finally {
                    guard.end(CrashGuard.Work.Hearing)
                }
            }
            val outcome = if (judge && written.doubts.isNotEmpty()) {
                // The brain and a hearing model together may be too much for the memory.
                whisper.unload()
                soFar = Progress(Stage.Words, 0f, soFar.lines, soFar.voices, ear = soFar.ear, judging = true, from = 0.9f)
                report(id, soFar)
                llm.borrow { Council(llm::weigh).settle(written, witnesses, ::moved) }
            } else {
                Council().settle(written, witnesses)
            }
            val transcript = outcome.transcript.copy(heard = written.heard?.copy(along = witnesses.size, judged = outcome.judged, settled = outcome.changes))
            val lines = lines(transcript.segments)
            report(id, Progress(Stage.Storing, 1f, lines, diarization.voices.size))
            withContext(NonCancellable) {
                if (store(id, transcript.copy(heard = transcript.heard?.copy(voicesMs = voicesMs)), lines, diarization)) {
                    _understood.emit(id)
                    notifications.understood(id, dialogue.title, words = lines.isNotEmpty())
                } else if (id !in abandoned) {
                    // It had a text, and this time not a word came out. The text stays.
                    _errors.update { it + (id to NOT_A_WORD) }
                    notifications.understood(id, dialogue.title, words = false, kept = true)
                }
                // How fast the model was here is worth knowing whatever became of the text. A note that cannot be written costs nothing else.
                for (one in others + transcript) runCatching { notes.heard(one.ear, one.heard) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: NoModelException) {
            // Somebody has just deleted it. This one waits for its turn like the others, with whatever model there is then.
        } catch (e: Exception) {
            if (id in abandoned) return
            // A hearing model that has come into use while the others were at it was not asked, and nobody takes up a failed
            // conversation after that: this one waits for its turn once more, and that model is the first to listen.
            if (anotherHasCome(asked, dialogue)) return
            _errors.update { it + (id to e.inWords("Κάτι πήγε στραβά.")) }
            dialogues.markFailed(id)
        } finally {
            guard.end(CrashGuard.Work.Listening)
            files.tracks.delete()
            _progress.update { it - id }
        }
    }

    /**
     * The hearing models that may listen to a conversation, in the order in which they are asked: the one in use, and
     * the others on the phone, for when it gives nothing. Where there is a text already, only those that would better it.
     * When several were chosen to listen together, the one that hears best comes before the one in use: what the others
     * say only helps to choose among its readings.
     * With them, whether the one in use is alone: no other one on the phone may work and knows the language that is
     * spoken. Such a one need not be among those that listen to this conversation.
     */
    private suspend fun whoListens(dialogue: DialogueEntity): Pair<List<ModelFile>, Boolean> {
        val all = hearingModels()
        val first = all.firstOrNull { it.active } ?: throw NoModelException("Δεν έχει οριστεί μοντέλο ακοής.")
        val spoken = settings.current().language
        val fit = capable(all, notes.all.first()).filter { it != first && (!it.sharp || spoken in Recommended.SHARP_LANGUAGES) }
        val others = if (dialogues.hasText(dialogue.id)) fit.filter { Recommended.betters(it, dialogue.ear, dialogue.language, spoken) } else fit
        val best = (listOf(first) + along(first)).minBy { Recommended.rank(it) }
        return (listOf(best, first) + others.sortedWith(ModelStore.bestFirst(spoken))).distinct() to fit.isEmpty()
    }

    /** Whoever listens [together], without the one that writes. */
    private suspend fun along(writer: ModelFile): List<ModelFile> {
        val now = settings.current()
        return together(hearingModels(), notes.all.first(), now.council, now.language).filter { it.name != writer.name }
    }

    /**
     * Whether the hearing model in use is none of those that were [asked], and one that this conversation would be given
     * to: it knows the language, and there is no text yet, or one that it would better. Such a model has arrived, or
     * somebody has chosen it, while the others were at work. One that only took the place of a model that failed
     * leaves a text as it is, as [spare] does.
     */
    private suspend fun anotherHasCome(asked: Map<String, Long>?, dialogue: DialogueEntity): Boolean {
        asked ?: return false
        val now = hearingModels().firstOrNull { it.active } ?: return false
        if (asked[now.name] == now.file.lastModified()) return false
        val spoken = settings.current().language
        if (now.sharp && spoken !in Recommended.SHARP_LANGUAGES) return false
        return !dialogues.hasText(dialogue.id) || Recommended.betters(now, dialogue.ear, dialogue.language, spoken)
    }

    /**
     * The app has come to a bad end again and again while the hearing model of this [name] was at work: it is too
     * much for the phone. False when it was not that, or when there is nothing to go on with: neither another model, nor
     * the light way for this one.
     */
    private suspend fun tooMuch(name: String?): Boolean {
        val ear = hearingModels().firstOrNull { it.name == name } ?: return false
        suspend fun light() = notes.of(ear.name).trial?.goesLight(ear.sharp) == true
        val before = light()
        tryout.retire(ear, Trial(end = Trial.End.Fatal))
        return models.active(ModelKind.Speech) != ear.file || !before && light()
    }

    private suspend fun hearingModels(): List<ModelFile> = models.models.first().filter { it.kind == ModelKind.Speech }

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

    private fun report(id: Long, progress: Progress) = _progress.update { if (id in abandoned) it else it + (id to progress) }

    companion object {
        /** Among the [errors]: a second hearing that ran to its end and found no words. The text from before was kept. */
        const val NOT_A_WORD = "Αυτή τη φορά δεν ξεχώρισα λόγια."

        /** Nobody reads it: the conversation waits for the hearing model that is in use then. */
        private const val GONE = "Το μοντέλο ακοής δεν είναι πια εδώ."
    }
}

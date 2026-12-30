package com.whisperlm.app.processing

import android.content.Context
import com.whisperlm.app.core.CrashGuard
import com.whisperlm.app.core.di.AppScope
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.memoryIsTight
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.domain.Trial
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelImporter
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.whisper.DeadModelException
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.WhisperEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The hearing model that is being tried right now, by the name of its file, and how far it is. */
data class Trying(val model: String, val fraction: Float = 0f)

/**
 * Lets a hearing model listen to the recording that comes with the app and counts how many of its words it
 * writes, see [Trial]. Half a minute shows whether a model works on this phone and how fast it is.
 *
 * One that fails does not stay in use when there is another that may work: the next recording would be given to it.
 */
@Singleton
class Tryout @Inject constructor(
    @ApplicationContext private val context: Context,
    @AppScope private val scope: CoroutineScope,
    private val whisper: WhisperEngine,
    private val llm: LlmEngine,
    private val importer: ModelImporter,
    private val models: ModelStore,
    private val settings: AppSettings,
    private val notes: EarNotes,
    private val files: AppFiles,
    private val keepAlive: KeepAlive,
    private val guard: CrashGuard,
) {
    private val _running = MutableStateFlow<Trying?>(null)
    val running: StateFlow<Trying?> = _running
    private val turn = Mutex()

    /** The hearing models whose trial has failed a moment ago, with the times of their files. See [justFailed]. */
    private val failures = ConcurrentHashMap<String, Long>()

    /** A trial that brought down the whole app could not say so itself. */
    private val lastTime = scope.launch {
        runCatching {
            val name = guard.diedOf(CrashGuard.Work.Trying) ?: return@runCatching
            val fatal = Trial(end = Trial.End.Fatal)
            hearingModels().firstOrNull { it.name == name }?.let { retire(it, fatal) } ?: notes.tried(name, fatal)
        }
    }

    /** From here on it is known what the last run of the app has left behind. */
    suspend fun settled() = lastTime.join()

    /** Somebody wants to know. Not while a conversation is being written down: the trial would have to wait for its end. */
    fun start(model: ModelFile): Job? {
        if (keepAlive.busy.value || !_running.compareAndSet(null, Trying(model.name))) return null
        return scope.launch {
            try {
                // Whoever goes to fetch the next model meanwhile leaves the app. Without a word to Android the trial would
                // then crawl and stand still, and the pace it notes would not be the model's.
                keepAlive.whileWorking { of(model) }
            } catch (_: IOException) {
                // No room for the recording of the trial. It can be tried again.
            } finally {
                // When the trial never got its turn.
                _running.compareAndSet(Trying(model.name), null)
            }
            // A conversation that has begun in the meantime needs a model itself.
            if (!keepAlive.busy.value) whisper.unload()
        }
    }

    /** A model that has just arrived is tried at once, but not next to other work: that would say little about its pace, and disturb the measuring of a new mind. */
    suspend fun welcome(model: ModelFile) {
        delay(2_000)
        do {
            // Only before somebody's eyes: what begins while the app is not on the screen may not ask Android for time. The four
            // minutes below would also pass while the app stands still. Whoever does not come back leaves the trial to the first conversation.
            while (!keepAlive.inFront) delay(2_000)
            if (!model.file.exists() || notes.of(model.name).trial != null) return
            withTimeoutOrNull(PATIENCE_MS) {
                combine(importer.state, llm.testingGpu, llm.answering) { coming, testing, answering -> coming?.copying != true && !testing && !answering }.first { it }
            } ?: return
            // Somebody may have left while the other work went on: then it waits for them once more.
        } while (!keepAlive.inFront)
        withTimeoutOrNull(PATIENCE_MS) { start(model)?.join() }
    }

    /**
     * Tries it now, whatever else is going on, and takes a note of what came of it. One that fails gives way to the
     * next best one that may work, whoever wanted to know. Somebody can still choose it again.
     *
     * @param again also when it is noted already that it works; false for whoever only needs to know that
     */
    @Throws(IOException::class)
    suspend fun of(model: ModelFile, again: Boolean = true): Trial = turn.withLock {
        lastTime.join()
        // Somebody else may have found it out while this one waited for its turn.
        if (!again) notes.of(model.name).trial?.takeIf { !it.failed(model.sharp) || it.tooMuch || justFailed(model) }?.let { return@withLock it }
        _running.value = Trying(model.name)
        try {
            val stamp = model.file.lastModified()
            val audio = withContext(Dispatchers.IO) { files.bundled("trial", "greek.wav") }
            guard.begin(CrashGuard.Work.Trying, model.name)
            if (context.memoryIsTight()) llm.sleep()
            val trial = listen(model, audio)
            // Somebody may have deleted it meanwhile, or put another file in its place. The note would be taken for one about that.
            if (stamp != 0L && model.file.lastModified() == stamp) {
                notes.tried(model.name, trial)
                if (trial.failed(model.sharp)) {
                    failures[model.name] = stamp
                    replace(model)
                } else {
                    failures -= model.name
                }
            }
            trial
        } finally {
            guard.end(CrashGuard.Work.Trying)
            _running.value = null
        }
    }

    /**
     * Whether its trial has failed since the last [afresh]. One that failed long ago may work by now, and is tried again
     * before it listens; one that failed a moment ago would only fail once more, before every conversation that waits.
     */
    fun justFailed(model: ModelFile): Boolean = failures[model.name]?.let { it == model.file.lastModified() } == true

    /** From here on those that failed may work again: a new round of conversations begins, or somebody has chosen this [model] once more. */
    fun afresh(model: ModelFile? = null) {
        if (model == null) failures.clear() else failures -= model.name
    }

    /** A hearing model that does not work on this phone. The next best one that may work is in use from now on. */
    suspend fun retire(ear: ModelFile, trial: Trial) {
        notes.tried(ear.name, trial)
        replace(ear)
    }

    /** Takes a model out of use of which it is noted that it does not work, when there is another one that may. */
    private suspend fun replace(ear: ModelFile) {
        val all = hearingModels()
        // Somebody may have chosen another one in the meantime.
        if (all.none { it.active && it.file == ear.file }) return
        ModelStore.successor(capable(all, notes.all.first()), settings.current().language)?.let { models.activate(ModelKind.Speech, it.name) }
    }

    private suspend fun hearingModels(): List<ModelFile> = models.models.first().filter { it.kind == ModelKind.Speech }

    private suspend fun listen(model: ModelFile, audio: File): Trial = try {
        // Twenty seconds of sound take a model that is of use here less than a minute. One that is still at it after
        // five would need more than half a day for an hour of conversation, and nobody is to wait for the end of that.
        val transcript = withTimeoutOrNull(limitMs) {
            whisper.transcribe(
                audio, "el", emptyList(),
                object : WhisperEngine.Listener {
                    override fun onProgress(fraction: Float) {
                        _running.value = Trying(model.name, fraction)
                    }

                    override fun onSegment(segment: TranscriptSegment) = Unit
                },
                model.file,
            )
        } ?: return Trial(end = Trial.End.Slow)
        notes.heard(model.name, transcript.heard)
        Trial.of(transcript.segments.joinToString(" ") { it.text })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // What the app itself could not unpack or store says nothing about the model.
        if (e is IOException && e !is Complaint) throw e
        Trial(end = if (e is DeadModelException && e.unreadable) Trial.End.Unreadable else Trial.End.Broken)
    }

    /** How long a trial may take before it is stopped. */
    @Volatile internal var limitMs = LIMIT_MS

    companion object {
        private const val PATIENCE_MS = 240_000L

        /** Fifteen times the length of the recording: a model that slow needs fifteen hours for one of conversation. */
        const val LIMIT_MS = 300_000L
    }
}

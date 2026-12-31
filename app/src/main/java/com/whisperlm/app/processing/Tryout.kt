package com.whisperlm.app.processing

import android.content.Context
import android.os.SystemClock
import com.whisperlm.app.core.CrashGuard
import com.whisperlm.app.core.di.AppScope
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.memory
import com.whisperlm.app.core.memoryIsTight
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNote
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.domain.Trial
import com.whisperlm.app.ml.NativeRuntime
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.models.Condition
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelImporter
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.whisper.DeadModelException
import com.whisperlm.app.ml.whisper.Transcript
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.WhisperEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The hearing model that is being tried right now, by the name of its file, what goes on, and how far that is. */
data class Trying(val model: String, val fraction: Float = 0f, val step: Step = Step.Listening) {
    enum class Step {
        /** Its file is compared with what it should be. */
        File,
        Listening,

        /** That gave nothing, and it listens once more in the light way. */
        OtherWay,
    }
}

/**
 * Lets a hearing model listen to the recording that comes with the app and counts how many of its words it
 * writes, see [Trial]. Half a minute shows whether a model works on this phone and how fast it is.
 *
 * When it does not, the app finds out what it can about it, instead of sending somebody to download a gigabyte once
 * more on a guess: whether every piece of its file is right, and if so, whether the model works in the light way,
 * where other parts of the engine do the work and need little memory.
 *
 * One that fails does not stay in use when there is another that may work: the next recording would be given to it. It
 * comes back when it works after all, unless somebody has chosen another one since.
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
    private val runtime: NativeRuntime,
) {
    private val _running = MutableStateFlow<Trying?>(null)
    val running: StateFlow<Trying?> = _running
    private val turn = Mutex()

    /** Hearing models that had failed and work now, each as it is from here on: in use or not. */
    private val _recovered = MutableSharedFlow<ModelFile>(extraBufferCapacity = 4)
    val recovered: SharedFlow<ModelFile> = _recovered

    /** The hearing models whose trial has failed a moment ago, with the times of their files. See [justFailed]. */
    private val failures = ConcurrentHashMap<String, Long>()

    /** A trial that brought down the whole app could not say so itself. */
    private val lastTime = scope.launch {
        runCatching {
            val subject = guard.diedOf(CrashGuard.Work.Trying) ?: return@runCatching
            val name = subject.removeSuffix(LIGHT)
            val fatal = Trial(end = Trial.End.Fatal, light = subject != name)
            val model = hearingModels().firstOrNull { it.name == name } ?: return@runCatching notes.tried(name, fatal)
            val condition = condition(model)
            note(model, fatal.about(condition), condition, bad = true, "${way(fatal.light)}: ${fatal.end}, ${guard.lastEnd()}")
            replace(model)
        }
    }

    /** From here on it is known what the last run of the app has left behind. */
    suspend fun settled() = lastTime.join()

    /** Somebody wants to know. Not while a conversation is being written down: the trial would have to wait for its end. */
    fun start(model: ModelFile): Job? {
        if (keepAlive.busy.value || !_running.compareAndSet(null, begins(model))) return null
        return scope.launch {
            try {
                // Whoever goes to fetch the next model meanwhile leaves the app. Without a word to Android the trial would
                // then crawl and stand still, and the pace it notes would not be the model's.
                keepAlive.whileWorking {
                    lastTime.join()
                    val before = notes.of(model.name).trial
                    of(model)
                    // As it is noted: nothing is about a file that has gone in the meantime, or whose place another one has taken. One
                    // that is damaged may write most of the words all the same, but it is not to be the one that listens.
                    val now = notes.of(model.name).trial
                    if (before?.failed(model.sharp) == true && now != null && !now.failed(model.sharp) && now.hurt == 0) comesBack(model, before)
                }
            } catch (_: IOException) {
                // No room for the recording of the trial. It can be tried again.
            } finally {
                // When the trial never got its turn.
                _running.compareAndSet(begins(model), null)
            }
            // A conversation that has begun in the meantime needs a model itself.
            if (!keepAlive.busy.value) whisper.unload()
        }
    }

    /**
     * Tries a model that has just arrived, or that may work after all, as soon as nothing stands against it. Only before somebody's
     * eyes: what begins while the app is not on the screen may not ask Android for time. And not next to other work: that
     * would say little about its pace, and disturb the measuring of a new mind. Until then a conversation may find it out.
     */
    suspend fun welcome(model: ModelFile) {
        while (true) {
            // Conversations that wait come first. After a start of the app they begin right now.
            delay(2_000)
            if (!model.file.exists() || notes.of(model.name).trial?.mayYetWork(model.sharp) == false) return
            if (!keepAlive.inFront || keepAlive.recording || importer.state.value?.copying == true || llm.testingGpu.value || llm.answering.value) continue
            start(model)?.let { return it.join() }
        }
    }

    /**
     * Models that have failed and may work all the same are tried once more when the app starts: in the light way, when the
     * usual one was too much for the phone, and in both, when a version of the app failed them that knew only one.
     */
    suspend fun secondChances() {
        lastTime.join()
        for (model in hearingModels()) if (notes.of(model.name).trial?.mayYetWork(model.sharp) == true) welcome(model)
    }

    /**
     * It works after all. It is in use again when only the app had taken it out, and nobody has chosen another one since.
     * Older versions of the app did not note that: after those it is, when it is the better one of the two.
     */
    private suspend fun comesBack(model: ModelFile, before: Trial) {
        val now = settings.current()
        val inUse = hearingModels().firstOrNull { it.active }
        val wanted = if (now.displaced == null && before.light == null) ModelStore.successor(listOfNotNull(inUse, model), now.language)?.name else now.displaced
        if (wanted == model.name) models.activate(ModelKind.Speech, model.name)
        _recovered.emit(model.copy(active = model.name == settings.current().whisperModel))
    }

    /**
     * There is one engine. Whoever gives it a conversation waits until no trial is going on, and the other way round: the
     * time in which a model only waits would be counted as its own, and the end of the app would be laid to it.
     */
    suspend fun <T> alone(listen: suspend () -> T): T = turn.withLock { listen() }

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
        val noted = notes.of(model.name).trial
        if (!again) noted?.takeIf { !it.failed(model.sharp) || it.tooMuch || justFailed(model) }?.let { return@withLock it }
        _running.value = begins(model)
        try {
            val stamp = model.file.lastModified()
            val audio = withContext(Dispatchers.IO) { files.bundled("trial", "greek.wav") }
            // Somebody may delete it meanwhile, or put another file in its place. The note would be taken for one about that.
            val here = { stamp != 0L && model.file.lastModified() == stamp }
            val condition = condition(model)
            if (context.memoryIsTight()) llm.sleep()
            var trial = listen(model, audio, condition, light = noted?.goesLight(model.sharp) == true, Trying.Step.Listening, here)
            // One that has just taken minutes is left alone for now.
            if (trial.mayYetWork(model.sharp) && !trial.tooMuch) trial = listen(model, audio, condition, light = true, Trying.Step.OtherWay, here)
            if (here()) {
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
        val noted = notes.of(ear.name).trial
        // What a trial has shown is noted already. A conversation knows neither in which way the model was at work, nor what its file is like.
        if (trial != noted) {
            val condition = condition(ear)
            val light = noted?.goesLight(ear.sharp) == true
            note(ear, trial.copy(light = light).about(condition), condition, bad = true, "Σε συνομιλία, ${way(light)}: ${trial.end}" + if (trial.end == Trial.End.Fatal) ", ${guard.lastEnd()}" else "")
        }
        replace(ear)
    }

    /**
     * A hearing model has broken off in a conversation. What the engine says about that is kept.
     *
     * @return whether it is to listen to the same recording once more: only its usual way has failed, for a reason that need
     *   not hold in the light one. That is the way it goes from here on.
     */
    suspend fun brokeOff(ear: ModelFile, why: Complaint): Boolean {
        // Without a reason it was stopped, or is gone. And a recording that cannot be read says nothing about the model.
        val reason = why.reason.takeUnless { it.isEmpty() || it.startsWith("sound") } ?: return false
        val light = notes.of(ear.name).trial?.goesLight(ear.sharp) == true
        val condition = condition(ear)
        val broken = Trial(end = Trial.End.Broken).about(condition)
        val again = !light && broken.goesLight(ear.sharp) && reason.substringBefore(':') in LIGHT_MAY_DO
        return try {
            note(ear, broken.takeIf { again }, condition, bad = true, "Σε συνομιλία, ${way(light)}: $reason")
            again
        } catch (_: IOException) {
            // Where no note can be taken, it would only go the same way again.
            false
        }
    }

    /** Whether the file is what it should be, as far as anybody knows. */
    private suspend fun condition(model: ModelFile): Condition? = try {
        models.inspect(model) { done -> _running.update { if (it?.model == model.name && it.step == Trying.Step.File) it.copy(fraction = done) else it } }
    } catch (_: IOException) {
        null
    }

    private fun Trial.about(condition: Condition?) = copy(pieces = condition?.pieces ?: 0, hurt = condition?.hurt?.size ?: 0)

    /**
     * Takes a note of a [trial], if there is one, and of [what] has happened, below what has happened before. It is for whoever
     * is to find out why a model does not work on a phone that they do not have. Nothing of any conversation is in here.
     */
    private suspend fun note(model: ModelFile, trial: Trial?, condition: Condition?, bad: Boolean, what: String) {
        val file = when {
            condition == null -> "άγνωστο αρχείο"
            condition.hurt.isEmpty() -> "και τα ${condition.pieces} κομμάτια σωστά"
            else -> "λάθος ${condition.hurt.size} από ${condition.pieces} κομμάτια: ${condition.hurt.joinToString(" ")}"
        }
        val time = SimpleDateFormat("dd/MM HH:mm", Locale.ROOT).format(Date())
        val line = (if (bad) EarNote.WRONG else EarNote.FINE) + "$time ${what.replace('\n', ' ')}"
        val log = (notes.of(model.name).log + line).takeLast(LINES)
        notes.tried(model.name, trial, (listOf(runtime.described(), "${model.name}, ${model.sizeBytes} bytes, $file") + log).joinToString("\n"))
    }

    /** Takes a model out of use of which it is noted that it does not work, when there is another one that may. */
    private suspend fun replace(ear: ModelFile) {
        val all = hearingModels()
        // Somebody may have chosen another one in the meantime.
        if (all.none { it.active && it.file == ear.file }) return
        val now = settings.current()
        ModelStore.successor(capable(all, notes.all.first()), now.language)?.let { settings.setWhisperModel(it.name, displaced = now.displaced ?: ear.name) }
    }

    private suspend fun hearingModels(): List<ModelFile> = models.models.first().filter { it.kind == ModelKind.Speech }

    /** Lets it listen in one of the two ways. What came of it is noted at once, if the file is still [here]: the other way may bring the app down. */
    private suspend fun listen(model: ModelFile, audio: File, condition: Condition?, light: Boolean, step: Trying.Step, here: () -> Boolean): Trial {
        _running.value = Trying(model.name, step = step)
        val free = context.memory().availMem shr 20
        guard.begin(CrashGuard.Work.Trying, if (light) model.name + LIGHT else model.name)
        val begun = SystemClock.elapsedRealtime()
        var said = ""
        val trial = try {
            // Twenty seconds of sound take a model that is of use here less than a minute. One that is still at it after
            // five would need more than half a day for an hour of conversation, and nobody is to wait for the end of that.
            val transcript = withTimeoutOrNull(limitMs) { ear(model, audio, light) { _running.value = Trying(model.name, it, step) } }
            if (transcript == null) {
                Trial(end = Trial.End.Slow)
            } else {
                val text = transcript.segments.joinToString(" ") { it.text }
                said = "«${text.take(400)}», ${transcript.heard?.encoded()}"
                // How fast it is, is worth knowing of one that works.
                Trial.of(text).also { if (!it.failed(model.sharp)) notes.heard(model.name, transcript.heard) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // What the app itself could not unpack or store says nothing about the model.
            if (e is IOException && e !is Complaint) throw e
            said = (e as? Complaint)?.reason?.ifEmpty { e.message } ?: "$e"
            Trial(end = (e as? DeadModelException)?.end ?: Trial.End.Broken)
        }.copy(light = light).about(condition)
        val seconds = (SystemClock.elapsedRealtime() - begun) / 1000
        if (here()) note(model, trial, condition, trial.failed(model.sharp), "${way(light)}: ${trial.end}, $seconds s, ${trial.right} από ${Trial.WORDS} λέξεις, ελεύθερα $free MB, $said")
        return trial
    }

    private fun way(light: Boolean?) = if (light == true) "Ελαφρύς τρόπος" else "Συνηθισμένος τρόπος"

    private fun begins(model: ModelFile) = Trying(model.name, step = Trying.Step.File)

    /** How a model comes to listen. In a test there is no engine, and somebody else stands here. */
    internal var ear: suspend (model: ModelFile, audio: File, light: Boolean, onProgress: (Float) -> Unit) -> Transcript = { model, audio, light, onProgress ->
        val listener = object : WhisperEngine.Listener {
            override fun onProgress(fraction: Float) = onProgress(fraction)
            override fun onSegment(segment: TranscriptSegment) = Unit
        }
        whisper.transcribe(audio, "el", emptyList(), listener, model.file, light = light)
    }

    /** How long a trial may take before it is stopped. */
    @Volatile internal var limitMs = LIMIT_MS

    companion object {
        /** Behind the name of a model that is being tried in the light way. No file in the app has it in its name. */
        private const val LIGHT = "?light"

        /** The reasons of the engine that have to do with how it computes. Of all others the light way would be no better off. */
        private val LIGHT_MAY_DO = setOf("memory", "compute", "numbers")

        /** So many lines about what has happened with a model are kept. */
        private const val LINES = 10

        /** Fifteen times the length of the recording: a model that slow needs fifteen hours for one of conversation. */
        const val LIMIT_MS = 300_000L
    }
}

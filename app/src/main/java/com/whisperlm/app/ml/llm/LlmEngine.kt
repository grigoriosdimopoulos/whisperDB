package com.whisperlm.app.ml.llm

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.CrashGuard
import com.whisperlm.app.core.Journal
import com.whisperlm.app.core.Wakefulness
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.memory
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.GpuMode
import com.whisperlm.app.ml.NativeRuntime
import com.whisperlm.app.ml.gpu.GpuProbe
import com.whisperlm.app.ml.joined
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.processing.KeepAlive
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class LlmMessage(val role: String, val content: String) {
    companion object {
        const val SYSTEM = "system"
        const val USER = "user"
        const val ASSISTANT = "assistant"
    }
}

data class LoadedModel(
    val file: File,
    val name: String,
    val description: String,
    val contextSize: Int,
    val onGpu: Boolean,
    val device: String,
    val threads: Int,
    val tuning: Tuning?,
    /** Into how many pieces a Greek letter falls apart. A model that learned Greek needs about half a piece. */
    val piecesPerGreekLetter: Float = 0.5f,
    /** It is used where it lies in its file, because it is large for this phone. */
    val light: Boolean = false,
    /** When its file was written: another one may come in its place, under the same name. */
    val written: Long = 0,
) {
    /** Without Greek words in its vocabulary a model reads and writes them letter by letter: slowly, and mostly wrong. */
    val knowsGreek: Boolean get() = piecesPerGreekLetter < 0.8f
}

sealed interface LlmState {
    /** No chat model has been chosen yet. */
    data object Missing : LlmState
    data object Asleep : LlmState
    data class Waking(val progress: Float, override val who: File? = null) : LlmState
    /** Finding out how this phone runs the model fastest. */
    data class Tuning(override val who: File? = null) : LlmState
    data class Ready(val model: LoadedModel) : LlmState {
        override val who: File get() = model.file
    }
    data class Failed(val reason: String, override val who: File? = null) : LlmState

    /** Which of the models this is about. */
    val who: File? get() = null
}

sealed interface LlmEvent {
    data class Reading(val done: Int, val total: Int) : LlmEvent
    data class Text(val text: String) : LlmEvent
    data class Finished(val stats: LlmStats) : LlmEvent
}

data class LlmStats(
    val reason: Int,
    val promptTokens: Int,
    val reusedTokens: Int,
    val outputTokens: Int,
    val promptMs: Long,
    val outputMs: Long,
) {
    val tokensPerSecond: Float get() = if (outputMs > 0) outputTokens * 1000f / outputMs else 0f

    companion object {
        const val DONE = 0
        const val LENGTH = 1
        const val CANCELLED = 2
        const val TOO_LONG = 3
        const val ERROR = 4
    }
}

/** A mind that somebody has chosen was opened, or could not be. One that is [hurt] opens like any other: nobody sees from that that its file is damaged. */
data class Opened(val file: File, val works: Boolean, val hurt: Boolean = false) {
    /** There is nothing more to say about it, and it can be asked something. */
    val fine: Boolean get() = works && !hurt

    fun inWords(): String =
        "Το ${Recommended.title(file.name, file.length())} " + if (!works) "δεν άνοιξε" else if (hurt) "άνοιξε, αλλά το αρχείο του χάλασε στη λήψη" else "άνοιξε και είναι έτοιμο"
}

/**
 * The chat model. Everything that touches it runs on one thread of its own and
 * takes turns: loading, measuring, answering, unloading. Nothing can pull the
 * model away while it is speaking. Where several think together, each comes in the
 * place of the one before it.
 */
@Singleton
class LlmEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val runtime: NativeRuntime,
    private val store: ModelStore,
    private val files: AppFiles,
    private val settings: AppSettings,
    private val gpu: GpuProbe,
    private val keepAlive: KeepAlive,
    private val guard: CrashGuard,
    private val wakefulness: Wakefulness,
    private val journal: Journal,
) : Mind {
    private val dispatcher = Executors.newSingleThreadExecutor { Thread(it, "mneme-llm") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** The thread alone is not enough: while one task reads a setting, another could slip in. */
    private val turn = Mutex()

    private val _state = MutableStateFlow<LlmState>(LlmState.Asleep)
    override val state: StateFlow<LlmState> = _state

    /** What is wrong with those that did not wake up or brought the app down, by the name of their file, until they do wake up. */
    private val _troubles = MutableStateFlow<Map<String, String>>(emptyMap())
    val troubles: StateFlow<Map<String, String>> = _troubles

    /** Who was chosen last and has to wait, because something else is still going on. */
    private val _waiting = MutableStateFlow<File?>(null)
    val waiting: StateFlow<File?> = _waiting

    /** Counts how often somebody was chosen, see [open]. */
    private val choices = AtomicInteger()

    /** The one that is to be deleted, see [letGo]. */
    @Volatile private var unwanted: File? = null

    /** What came of the last one that was chosen, as soon as it is known. */
    private val _opened = MutableSharedFlow<Opened>(extraBufferCapacity = 4)
    val opened: SharedFlow<Opened> = _opened

    /** True while an answer is being made; everything else that needs the processor should wait. */
    private val _answering = MutableStateFlow(false)
    val answering: StateFlow<Boolean> = _answering

    /** True while the graphics processor is being tried out. */
    private val _testingGpu = MutableStateFlow(false)
    val testingGpu: StateFlow<Boolean> = _testingGpu

    @Volatile private var loaded: LoadedModel? = null
    @Volatile private var currentStop = AtomicBoolean()

    /** Counts every [stop]. A measurement during which it changed was cut short and says nothing. */
    private val stops = AtomicInteger()

    /** Counts how often somebody came to talk, see [borrow]. */
    private val visitors = AtomicInteger()
    @Volatile private var gpuTest: Job? = null
    @Volatile private var quiet: Job? = null

    /** The beginning of every conversation, to be read again when a measurement has wiped it out. */
    @Volatile private var beginning: List<LlmMessage>? = null

    /** Whether [lookBack] has been done, and what it found. */
    private var lookedBack = false
    private var hopeless: String? = null

    /**
     * Once after every start: with which model did the app come to a bad end the last time? That one is used in the way
     * that needs less memory from now on. If it was already, nothing is left to try.
     */
    private suspend fun lookBack() {
        if (lookedBack) return
        lookedBack = true
        val name = guard.lastDiedOf(CrashGuard.Work.Waking) ?: return
        val size = store.models.first().firstOrNull { it.kind == ModelKind.Chat && it.name == name }?.sizeBytes ?: 0
        val next = if (settings.spares(name)) {
            hopeless = name
            "Έγινε ξανά, μάλλον δεν του φτάνει η μνήμη αυτού του κινητού. Διάλεξε έναν μικρότερο."
        } else {
            settings.setSpares(name, true)
            // It is not as fast in that way.
            settings.setTuning(name, null)
            // This end is told and counted. Otherwise the next start would find it once more and call it a second one, although nothing was opened in between.
            guard.begin(CrashGuard.Work.Waking, name)
            if (light(size, phoneMemory(), true) && !light(size, phoneMemory(), false)) "Από εδώ και πέρα τον ανοίγω με τρόπο που θέλει λιγότερη μνήμη, αλλά αργεί περισσότερο." else "Αν ξαναγίνει, διάλεξε άλλον."
        }
        _troubles.update { it + (name to "Όσο δούλευε, η εφαρμογή έκλεισε απότομα. $next") }
    }

    private fun phoneMemory(): Long = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem

    override suspend fun hopeless(): String? = withContext(dispatcher) {
        // Whoever asks for an answer is not to wait here for the end of a measurement: by then this has been done.
        if (!lookedBack) turn.withLock { lookBack() }
        hopeless
    }

    /**
     * Loads the model if it is not in memory already. With [urgent], somebody is
     * waiting for an answer: then nothing is measured, and a running test is broken off.
     */
    override suspend fun wakeUp(urgent: Boolean, who: File?): Boolean = withContext(dispatcher) {
        visitors.incrementAndGet()
        if (urgent) breakOffTest()
        turn.withLock { ensureLoaded(measure = !urgent, asked = urgent, who = who) }.also { if (it && !urgent) measureWhenQuiet() }
    }

    /** Gives the memory back, after an answer that is being made. */
    suspend fun sleep() = withContext(dispatcher) {
        breakOffTest()
        if (!_answering.value) stop()
        turn.withLock { unload() }
    }

    /**
     * Somebody has just chosen [who]: it is opened and measured now, whatever has happened with it before. What somebody
     * has asked for is finished first, and everything else gives way. Of several that were chosen only the last one is opened.
     * It goes on when somebody leaves the app meanwhile. Whoever calls this must not stop with a screen: what was begun would stay half done.
     */
    suspend fun open(who: File): Boolean {
        val choice = choices.incrementAndGet()
        _waiting.value = who
        // The thread may be busy with a measurement of the one before, which nobody needs any more.
        if (!_answering.value) stop()
        try {
            return keepAlive.whileFetching {
                withContext(dispatcher) {
                    visitors.incrementAndGet()
                    breakOffTest()
                    turn.withLock {
                        if (choices.get() != choice) return@withLock false
                        _waiting.value = null
                        ensureLoaded(measure = true, who = who).also {
                            // It is given another chance, and that lasts as long as it does not bring the app down again.
                            if (it && who.name == hopeless) hopeless = null
                            if (choices.get() == choice) {
                                _opened.tryEmit(Opened(who, it, hurt = who.name in settings.hurts.first()))
                                if (it) readBeginning()
                            }
                        }
                    }.also { if (it) measureWhenQuiet() }
                }
            }
        } finally {
            if (choices.get() == choice) _waiting.value = null
        }
    }

    /** The way in which the model in use is opened was changed. False also when another one has been chosen meanwhile, which comes next. */
    suspend fun reload(): Boolean = withContext(dispatcher) {
        breakOffTest()
        if (!_answering.value) stop()
        turn.withLock {
            unload()
            (ensureLoaded(measure = true) && _waiting.value == null).also { if (it) readBeginning() }
        }
    }

    /**
     * Somebody is about to delete [file]. Whatever is going on with it ends now, also when it is only being opened, and it is not
     * called one that did not open. Afterwards nothing reads from it any more.
     */
    suspend fun letGo(file: File) {
        // Whoever has chosen it does not want it any more. Another one that was chosen after it still comes.
        if (_waiting.value == file || _waiting.value == null && _state.value.who == file) {
            choices.incrementAndGet()
            _waiting.value = null
        }
        // While it only waits for its turn, somebody else may be answering.
        if (!uses(file)) return
        unwanted = file
        try {
            stop()
            // Another one that was chosen meanwhile comes in its place by itself, and stays.
            scope.launch {
                breakOffTest()
                turn.withLock { if (uses(file)) unload() }
            }
            _state.first { !uses(file) }
        } finally {
            unwanted = null
        }
    }

    /** Whether [file] is being read, or has been until now. */
    private fun uses(file: File): Boolean = loaded?.file == file || _state.value.who == file

    /** Finds out, in a process of its own, whether the graphics processor is right and faster with this model. */
    @Synchronized
    fun testGpu(who: File? = null) {
        if (gpuTest?.isActive == true) return
        gpuTest = scope.launch {
            turn.withLock {
                if (settings.current().gpu == GpuMode.Never || !ensureLoaded(measure = true, who = who)) return@launch
                val file = loaded!!.file
                val before = (loaded!!.tuning ?: return@launch).copy(gpu = Tuning.GpuResult.Untested)
                // One model in the memory is enough.
                unload()
                _testingGpu.value = true
                _state.value = LlmState.Tuning(file)
                try {
                    // Stays like this if the driver takes the whole phone down.
                    settings.setTuning(file.name, before.copy(gpu = Tuning.GpuResult.Crashed).serialize())
                    val after = wakefulness.hold("measuring").use { gpu.run(file, before) }
                    // Next to a recording that is being written down, nothing is as fast as it could be.
                    val fair = after.gpu != Tuning.GpuResult.Works || !keepAlive.busy.value
                    settings.setTuning(file.name, (if (fair) after else before).serialize())
                } catch (e: CancellationException) {
                    withContext(NonCancellable) { settings.setTuning(file.name, before.serialize()) }
                    throw e
                } finally {
                    _testingGpu.value = false
                }
                if (ensureLoaded(measure = false, who = file)) readBeginning()
            }
        }
    }

    /** What is not known yet about this phone is found out as soon as nobody has needed the model for a while. */
    private fun measureWhenQuiet() {
        quiet?.cancel()
        quiet = scope.launch {
            delay(QUIET_MS)
            val file = loaded?.file
            if (keepAlive.busy.value || _answering.value || file == null) return@launch
            if (loaded?.tuning == null) turn.withLock { if (loaded?.file == file && ensureLoaded(measure = true, who = file)) readBeginning() }
            val now = loaded?.takeIf { it.file == file } ?: return@launch
            // The graphics processor takes its memory from that of the phone, and does not give it back while it works. With a large
            // model that is not tried unasked: whoever has just chosen it wants to ask it something, and not to wait for minutes.
            if (now.tuning?.gpu == Tuning.GpuResult.Untested && !now.light && file.length() <= phoneMemory() / 4 && settings.current().gpu == GpuMode.Auto) testGpu(file)
        }
    }

    /** The test of the graphics processor can be done another time. */
    private suspend fun breakOffTest() {
        quiet?.cancel()
        gpuTest?.takeIf { it.isActive }?.cancelAndJoin()
    }

    override fun stop() {
        currentStop.set(true)
        stops.incrementAndGet()
        if (loaded != null) LlamaNative.nativeCancel()
    }

    /** Reads the fixed beginning of every conversation ahead of the first question. */
    override suspend fun warmUp(messages: List<LlmMessage>) = withContext(dispatcher) {
        beginning = messages
        readBeginning()
    }

    /**
     * This is also what an opening ends with. Before its first words nobody knows whether the phone has the room for a mind, and
     * for so long it is the one to blame when the app goes down. Afterwards it only lies there, and something else was the reason.
     */
    private fun readBeginning() {
        if (loaded == null) return
        val messages = beginning ?: FIRST_WORDS
        LlamaNative.nativeWarmUp(messages.roles(), messages.contents())
        guard.end(CrashGuard.Work.Waking)
    }

    override suspend fun countTokens(text: String): Int = withContext(dispatcher) {
        if (loaded == null) -1 else LlamaNative.nativeCountTokens(text.toByteArray())
    }

    override suspend fun countTokens(messages: List<LlmMessage>): Int = withContext(dispatcher) {
        if (loaded == null) -1 else LlamaNative.nativeCountChatTokens(messages.roles(), messages.contents())
    }

    /**
     * How likely each of these texts is after what was said [before] it, as the logarithm of its probability. The brain
     * only reads here and writes nothing. Whoever asks a question meanwhile comes in between. Null when there is no brain.
     */
    suspend fun weigh(before: String, texts: List<String>): FloatArray? = withContext(dispatcher) {
        turn.withLock {
            if (!ensureLoaded(measure = false, asked = false)) return@withLock null
            val values = LlamaNative.nativeWeigh(before.toByteArray(), Array(texts.size) { texts[it].toByteArray() })
            guard.end(CrashGuard.Work.Waking)
            values.takeIf { it.size == texts.size }
        }
    }

    /**
     * Work in the background that needs the brain. If it was asleep it goes to sleep again afterwards, because the memory
     * is for whoever listens next, unless somebody has come to talk to it meanwhile.
     */
    suspend fun <T> borrow(work: suspend () -> T): T {
        val asleep = loaded == null
        val before = visitors.get()
        try {
            return work()
        } finally {
            withContext(NonCancellable) {
                if (asleep && visitors.get() == before) sleep() else withContext(dispatcher) { turn.withLock { readBeginning() } }
            }
        }
    }

    override fun generate(messages: List<LlmMessage>, maxTokens: Int, temperature: Float, who: File?): Flow<LlmEvent> = callbackFlow {
        // A flag of its own for every answer: stopping one must not touch the next.
        val stopped = AtomicBoolean()
        currentStop = stopped
        visitors.incrementAndGet()
        val job = scope.launch {
            breakOffTest()
            turn.withLock {
                _answering.value = true
                try {
                    answer(messages, maxTokens, temperature, who, stopped)
                    close()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    close(e)
                } finally {
                    _answering.value = false
                }
            }
            measureWhenQuiet()
        }
        awaitClose {
            if (job.isActive) {
                stopped.set(true)
                if (currentStop === stopped) stop()
            }
        }
    }.buffer(Channel.UNLIMITED)

    private suspend fun ProducerScope<LlmEvent>.answer(messages: List<LlmMessage>, maxTokens: Int, temperature: Float, who: File?, stopped: AtomicBoolean) {
        if (!ensureLoaded(measure = false, who = who)) {
            throw Complaint((_state.value as? LlmState.Failed)?.reason ?: "Δεν υπάρχει μοντέλο συνομιλίας.")
        }
        val thinking = ThinkFilter()
        val result = LlamaNative.nativeGenerate(
            messages.roles(), messages.contents(), maxTokens, temperature, 40, 0.92f, 0.05f, 1f, 0,
            object : LlamaNative.GenerateListener {
                override fun onPrompt(done: Int, total: Int): Boolean {
                    trySend(LlmEvent.Reading(done, total))
                    return !stopped.get()
                }

                override fun onText(utf8: ByteArray): Boolean {
                    val visible = thinking.push(String(utf8, Charsets.UTF_8))
                    if (visible.isNotEmpty()) trySend(LlmEvent.Text(visible))
                    return !stopped.get()
                }
            },
        ) ?: throw Complaint("Η απάντηση διακόπηκε από σφάλμα.")
        guard.end(CrashGuard.Work.Waking)
        val rest = thinking.finish()
        if (rest.isNotEmpty()) trySend(LlmEvent.Text(rest))
        trySend(
            LlmEvent.Finished(
                LlmStats(result[0].toInt(), result[1].toInt(), result[2].toInt(), result[3].toInt(), result[4] / 1000, result[5] / 1000),
            ),
        )
    }

    /**
     * [who] is to be in the memory now, or the one in use. [asked]: somebody wants it now. Otherwise a model that has brought
     * the app down again and again is left alone.
     */
    private suspend fun ensureLoaded(measure: Boolean, asked: Boolean = true, who: File? = null): Boolean {
        val file = who ?: store.active(ModelKind.Chat)
        if (file == null) {
            unload()
            _state.value = LlmState.Missing
            return false
        }
        if (loaded?.file != file || loaded?.written != file.lastModified()) {
            unload()
            if (!runtime.available) {
                fail(file, "Ο επεξεργαστής αυτής της συσκευής δεν υποστηρίζεται.")
                return false
            }
            lookBack()
            if (guard.begin(CrashGuard.Work.Waking, file.name) >= CrashGuard.ENOUGH && !asked) {
                fail(file, "Αυτός ο νους έκλεισε απότομα την εφαρμογή δύο φορές. Διάλεξε ένα μικρότερο μοντέλο στο Ἐργαστήριον, ή ρώτα κάτι για να ξαναδοκιμάσω.")
                return false
            }
            distrustGpuAfterCrash()
            val tuning = settings.tuning(file.name)?.let(Tuning::parse)?.takeIf { it.fileSize == file.length() && it.measured }
            val wantGpu = settings.current().gpu == GpuMode.Auto && tuning?.gpuWins == true && runtime.initGpu() != null
            if (!load(file, tuning, wantGpu, givesWay = measure) && !(wantGpu && load(file, tuning, false, givesWay = measure))) return false
        }

        // While a recording is being written down, a measurement would only show how busy the phone is.
        if (measure && loaded?.tuning == null && !keepAlive.busy.value && !outdone(file)) {
            _state.value = LlmState.Tuning(file)
            tuneThreads(file)?.let { found ->
                journal.note("Γράφει ${found.outputSpeed}, διαβάζει ${found.promptSpeed} σύμβολα το δευτερόλεπτο, με ${found.threads} πυρήνες")
                settings.setTuning(file.name, found.serialize())
                loaded = loaded?.copy(tuning = found, threads = found.threads)
            }
        }
        _troubles.update { it - file.name }
        _state.value = LlmState.Ready(loaded!!)
        return true
    }

    /** Another one has been chosen in the place of this one, or this one is to be deleted. */
    private fun outdone(file: File): Boolean = file == unwanted || _waiting.value.let { it != null && it != file }

    private fun fail(file: File, reason: String) {
        _troubles.update { it + (file.name to reason) }
        _state.value = LlmState.Failed(reason, file)
    }

    /** The test was passed, and still the app went down with a model on the graphics processor. */
    private suspend fun distrustGpuAfterCrash() {
        val name = settings.gpuInUse() ?: return
        settings.setGpuInUse(null)
        if (!runtime.crashedLastTime()) return
        settings.tuning(name)?.let(Tuning::parse)?.let { settings.setTuning(name, it.copy(gpu = Tuning.GpuResult.Crashed).serialize()) }
    }

    /** [givesWay]: nobody waits for an answer of this one, and when another is chosen meanwhile, it is not opened to the end. */
    private suspend fun load(file: File, tuning: Tuning?, gpu: Boolean, givesWay: Boolean): Boolean {
        _state.value = LlmState.Waking(0f, file)
        val light = !gpu && light(file.length(), phoneMemory(), settings.spares(file.name))
        if (gpu) settings.setGpuInUse(file.name)
        val begun = SystemClock.elapsedRealtime()
        val written = file.lastModified()
        // Its file is as it should be, whatever the engine says about a model that it was told to leave alone.
        var gaveWay = false
        journal.note("Ανοίγω ${file.name}${if (gpu) ", κάρτα γραφικών" else if (light) ", μέσα από το αρχείο" else ""}, ελεύθερη μνήμη ${context.memory().availMem shr 20} MB")
        // Without room for the word list it still answers, only with a made-up word now and then.
        val words = runCatching { files.lexicon() }.getOrDefault(emptyList())
        val error = LlamaNative.nativeLoad(
            file.path.toByteArray(), CONTEXT_SIZE, tuning?.threads ?: 0, tuning?.threadsBatch ?: 0, gpu, light, words.joined(),
            object : LlamaNative.LoadListener {
                override fun onProgress(fraction: Float): Boolean {
                    _state.value = LlmState.Waking(fraction, file)
                    gaveWay = gaveWay || file == unwanted || givesWay && outdone(file)
                    return !gaveWay
                }
            },
        )?.let { String(it) }
        val seconds = (SystemClock.elapsedRealtime() - begun) / 1000
        journal.note(if (error == null) "Άνοιξε σε $seconds s" else if (gaveWay) "Έδωσε τη θέση του σε άλλον" else "Δεν άνοιξε, μετά από $seconds s: $error")
        if (error != null) {
            guard.end(CrashGuard.Work.Waking)
            loaded = null
            if (gaveWay || error == "cancelled") _state.value = LlmState.Asleep else fail(file, explain(error))
            return false
        }
        val (name, description, device) = String(LlamaNative.nativeInfoText(), Charsets.UTF_8).split('\n')
        val numbers = LlamaNative.nativeInfoNumbers()
        loaded = LoadedModel(
            file = file,
            name = name.ifBlank { file.nameWithoutExtension },
            description = description,
            contextSize = numbers[2].toInt(),
            onGpu = numbers[6] == 1L,
            device = device,
            threads = numbers[4].toInt(),
            tuning = tuning,
            piecesPerGreekLetter = LlamaNative.nativeCountTokens(GREEK.toByteArray()) / GREEK.count(Char::isLetter).toFloat(),
            light = light,
            written = written,
        )
        return true
    }

    /**
     * More threads are not always faster: writing an answer waits for memory, and
     * every phone has a different mix of cores. A second of measuring beats any rule.
     * Null if it was interrupted; the usual numbers will do until the next time.
     */
    private fun tuneThreads(file: File): Tuning? {
        val stopsBefore = stops.get()
        val started = SystemClock.elapsedRealtime()
        val fast = runtime.cores.second
        val candidates = listOf(fast - 2, fast - 1, fast).map { it.coerceIn(2, 8) }.distinct()
        var bestThreads = candidates.first()
        var bestSpeed = 0f
        var bestBatch = candidates.last()
        var bestBatchSpeed = 0f
        for (n in candidates) {
            LlamaNative.nativeSetThreads(n, n)
            val speed = LlamaNative.nativeBench(64, 8)
            if (stops.get() != stopsBefore || keepAlive.busy.value) {
                LlamaNative.nativeSetThreads(0, 0)
                return null
            }
            // A little more speed is not worth one more hot core.
            if (speed[1] > bestSpeed * 1.04f) {
                bestSpeed = speed[1]
                bestThreads = n
            }
            if (speed[0] > bestBatchSpeed * 1.04f) {
                bestBatchSpeed = speed[0]
                bestBatch = n
            }
            // A model that is much too large for this phone must not keep it busy for minutes.
            if (SystemClock.elapsedRealtime() - started > PATIENCE_MS) break
        }
        LlamaNative.nativeSetThreads(bestThreads, bestBatch)
        return Tuning(file.length(), bestThreads, bestBatch, bestBatchSpeed, bestSpeed)
    }

    private suspend fun unload() {
        loaded?.let {
            LlamaNative.nativeUnload()
            guard.end(CrashGuard.Work.Waking)
            loaded = null
            if (it.onGpu) withContext(NonCancellable) { settings.setGpuInUse(null) }
        }
        _state.value = LlmState.Asleep
    }

    private fun explain(code: String): String = when (code) {
        "not-a-chat-model" -> "Αυτό το αρχείο δεν είναι μοντέλο συνομιλίας."
        "context-failed" -> "Δεν έφτασε η μνήμη του κινητού για αυτό το μοντέλο. Δοκίμασε ένα μικρότερο."
        "model-unreadable" -> "Το αρχείο του μοντέλου δεν διαβάζεται. Ίσως δεν κατέβηκε ολόκληρο ή δεν χωράει στη μνήμη."
        else -> "Το μοντέλο δεν άνοιξε ($code)."
    }

    private fun List<LlmMessage>.roles() = Array(size) { this[it].role.toByteArray() }
    private fun List<LlmMessage>.contents() = Array(size) { this[it].content.toByteArray() }

    internal companion object {
        private const val CONTEXT_SIZE = 4096
        private const val PATIENCE_MS = 12_000L
        private const val QUIET_MS = 5_000L

        /** What a mind reads first when nobody has talked to it yet. */
        private val FIRST_WORDS = listOf(LlmMessage("system", "Απαντάς σύντομα και στα ελληνικά."))

        /** Everyday words, to see how well a model knows them. */
        private const val GREEK = "Η μνήμη κρατά όσα είπαμε χθες το βράδυ, και αύριο θα τα θυμηθούμε μαζί με τους φίλους μας."

        /**
         * Whether a model of so many [bytes] is used where it lies in its file, instead of from a copy that is laid out for this
         * processor. It reads more slowly that way, but a phone with so much [memory] can take the room back when it needs it, and
         * does not have to end the app. [tooMuch]: that has happened with this model. A small one was not to blame for it.
         */
        fun light(bytes: Long, memory: Long, tooMuch: Boolean): Boolean = bytes > memory / 2 || tooMuch && bytes > memory / 4
    }
}

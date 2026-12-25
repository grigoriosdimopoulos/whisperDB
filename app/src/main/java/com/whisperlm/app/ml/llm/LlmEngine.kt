package com.whisperlm.app.ml.llm

import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.GpuMode
import com.whisperlm.app.ml.NativeRuntime
import com.whisperlm.app.ml.gpu.GpuProbe
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.processing.KeepAlive
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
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
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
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
) {
    /** Without Greek words in its vocabulary a model reads and writes them letter by letter: slowly, and mostly wrong. */
    val knowsGreek: Boolean get() = piecesPerGreekLetter < 0.8f
}

sealed interface LlmState {
    /** No chat model has been chosen yet. */
    data object Missing : LlmState
    data object Asleep : LlmState
    data class Waking(val progress: Float) : LlmState
    /** Finding out how this phone runs the model fastest. */
    data object Tuning : LlmState
    data class Ready(val model: LoadedModel) : LlmState
    data class Failed(val reason: String) : LlmState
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

/**
 * The chat model. Everything that touches it runs on one thread of its own, in
 * order: loading, answering, unloading. Nothing can pull the model away while it
 * is speaking.
 */
@Singleton
class LlmEngine @Inject constructor(
    private val runtime: NativeRuntime,
    private val store: ModelStore,
    private val settings: AppSettings,
    private val gpu: GpuProbe,
    private val keepAlive: KeepAlive,
) {
    private val dispatcher = Executors.newSingleThreadExecutor { Thread(it, "mneme-llm") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _state = MutableStateFlow<LlmState>(LlmState.Asleep)
    val state: StateFlow<LlmState> = _state

    /** True while an answer is being made; everything else that needs the processor should wait. */
    private val _answering = MutableStateFlow(false)
    val answering: StateFlow<Boolean> = _answering

    /** True while the graphics processor is being tried out. */
    private val _testingGpu = MutableStateFlow(false)
    val testingGpu: StateFlow<Boolean> = _testingGpu

    @Volatile private var loaded: LoadedModel? = null
    @Volatile private var currentStop = AtomicBoolean()
    private var gpuTest: Job? = null

    /** Loads the active model if it is not in memory already. */
    suspend fun wakeUp(): Boolean = withContext(dispatcher) { ensureLoaded() }

    fun wakeUpInBackground() {
        scope.launch { ensureLoaded() }
    }

    fun sleep() {
        stop()
        scope.launch { unload() }
    }

    /** The active model was changed or removed. */
    suspend fun reload(): Boolean = withContext(dispatcher) {
        unload()
        ensureLoaded()
    }

    /** Finds out, in a process of its own, whether the graphics processor is right and faster. */
    fun testGpu() {
        if (gpuTest?.isActive == true) return
        gpuTest = scope.launch {
            if (settings.current().gpu == GpuMode.Never || !ensureLoaded()) return@launch
            val file = loaded!!.file
            val before = (loaded!!.tuning ?: return@launch).copy(gpu = Tuning.GpuResult.Untested)
            // One model in the memory is enough.
            unload()
            _testingGpu.value = true
            try {
                // Stays like this if the driver takes the whole phone down.
                settings.setTuning(file.name, before.copy(gpu = Tuning.GpuResult.Crashed).serialize())
                val after = gpu.run(file, before)
                settings.setTuning(file.name, after.serialize())
            } catch (e: CancellationException) {
                withContext(NonCancellable) { settings.setTuning(file.name, before.serialize()) }
                throw e
            } finally {
                _testingGpu.value = false
            }
            ensureLoaded()
        }
    }

    fun stop() {
        currentStop.set(true)
        if (loaded != null) LlamaNative.nativeCancel()
    }

    /** Reads the fixed beginning of every conversation ahead of the first question. */
    suspend fun warmUp(messages: List<LlmMessage>) = withContext(dispatcher) {
        if (loaded != null) LlamaNative.nativeWarmUp(messages.roles(), messages.contents())
    }

    suspend fun countTokens(text: String): Int = withContext(dispatcher) {
        if (loaded == null) -1 else LlamaNative.nativeCountTokens(text.toByteArray())
    }

    suspend fun countTokens(messages: List<LlmMessage>): Int = withContext(dispatcher) {
        if (loaded == null) -1 else LlamaNative.nativeCountChatTokens(messages.roles(), messages.contents())
    }

    fun generate(messages: List<LlmMessage>, maxTokens: Int, temperature: Float = 0.3f): Flow<LlmEvent> = callbackFlow {
        // A flag of its own for every answer: stopping one must not touch the next.
        val stopped = AtomicBoolean()
        currentStop = stopped
        val job = scope.launch {
            _answering.value = true
            try {
                if (!ensureLoaded()) {
                    close(IllegalStateException((_state.value as? LlmState.Failed)?.reason ?: "Δεν υπάρχει μοντέλο συνομιλίας."))
                    return@launch
                }
                val thinking = ThinkFilter()
                val result = LlamaNative.nativeGenerate(
                    messages.roles(), messages.contents(), maxTokens, temperature, 40, 0.92f, 0.05f, 1.07f, 0,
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
                )
                if (result == null) {
                    close(IllegalStateException("Η απάντηση διακόπηκε από σφάλμα."))
                    return@launch
                }
                val rest = thinking.finish()
                if (rest.isNotEmpty()) trySend(LlmEvent.Text(rest))
                trySend(
                    LlmEvent.Finished(
                        LlmStats(
                            result[0].toInt(), result[1].toInt(), result[2].toInt(), result[3].toInt(),
                            result[4] / 1000, result[5] / 1000,
                        ),
                    ),
                )
                close()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                close(e)
            } finally {
                _answering.value = false
            }
        }
        awaitClose {
            if (job.isActive) {
                stopped.set(true)
                if (currentStop === stopped) stop()
            }
        }
    }.buffer(Channel.UNLIMITED)

    private suspend fun ensureLoaded(): Boolean {
        // Somebody is waiting for the model: the test can be done another time.
        gpuTest?.takeIf { it.isActive && it !== currentCoroutineContext()[Job] }?.cancelAndJoin()
        val file = store.active(ModelKind.Chat)
        if (file == null) {
            unload()
            _state.value = LlmState.Missing
            return false
        }
        loaded?.let { if (it.file == file) return true }
        unload()
        if (!runtime.available) {
            _state.value = LlmState.Failed("Ο επεξεργαστής αυτής της συσκευής δεν υποστηρίζεται.")
            return false
        }

        distrustGpuAfterCrash()
        val tuning = settings.tuning(file.name)?.let(Tuning::parse)?.takeIf { it.fileSize == file.length() }
        val wantGpu = settings.current().gpu == GpuMode.Auto && tuning?.gpuWins == true && runtime.initGpu() != null
        if (!load(file, tuning, wantGpu) && !(wantGpu && load(file, tuning, false))) return false

        // While a recording is being written down, a measurement would only show how busy the phone is.
        if ((tuning == null || tuning.threads == 0) && !keepAlive.busy.value) {
            _state.value = LlmState.Tuning
            val found = tuneThreads(file)
            settings.setTuning(file.name, found.serialize())
            loaded = loaded?.copy(tuning = found, threads = found.threads)
        }
        _state.value = LlmState.Ready(loaded!!)
        return true
    }

    /** The test was passed, and still the app went down with a model on the graphics processor. */
    private suspend fun distrustGpuAfterCrash() {
        val name = settings.gpuInUse() ?: return
        settings.setGpuInUse(null)
        if (!runtime.crashedLastTime()) return
        settings.tuning(name)?.let(Tuning::parse)?.let { settings.setTuning(name, it.copy(gpu = Tuning.GpuResult.Crashed).serialize()) }
    }

    private suspend fun load(file: File, tuning: Tuning?, gpu: Boolean): Boolean {
        _state.value = LlmState.Waking(0f)
        if (gpu) settings.setGpuInUse(file.name)
        val error = LlamaNative.nativeLoad(
            file.path.toByteArray(), CONTEXT_SIZE, tuning?.threads ?: 0, tuning?.threadsBatch ?: 0, gpu,
            object : LlamaNative.LoadListener {
                override fun onProgress(fraction: Float): Boolean {
                    _state.value = LlmState.Waking(fraction)
                    return true
                }
            },
        )?.let { String(it) }
        if (error != null) {
            loaded = null
            _state.value = LlmState.Failed(explain(error))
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
        )
        return true
    }

    /**
     * More threads are not always faster: writing an answer waits for memory, and
     * every phone has a different mix of cores. A second of measuring beats any rule.
     */
    private fun tuneThreads(file: File): Tuning {
        val fast = runtime.cores.second
        val candidates = listOf(fast - 2, fast - 1, fast).map { it.coerceIn(2, 8) }.distinct()
        var bestThreads = candidates.first()
        var bestSpeed = 0f
        var bestBatch = candidates.last()
        var bestBatchSpeed = 0f
        for (n in candidates) {
            LlamaNative.nativeSetThreads(n, n)
            val speed = LlamaNative.nativeBench(64, 8)
            // A little more speed is not worth one more hot core.
            if (speed[1] > bestSpeed * 1.04f) {
                bestSpeed = speed[1]
                bestThreads = n
            }
            if (speed[0] > bestBatchSpeed * 1.04f) {
                bestBatchSpeed = speed[0]
                bestBatch = n
            }
        }
        LlamaNative.nativeSetThreads(bestThreads, bestBatch)
        return Tuning(file.length(), bestThreads, bestBatch, bestBatchSpeed, bestSpeed)
    }

    private suspend fun unload() {
        loaded?.let {
            LlamaNative.nativeUnload()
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

    private companion object {
        const val CONTEXT_SIZE = 4096
        /** Everyday words, to see how well a model knows them. */
        const val GREEK = "Η μνήμη κρατά όσα είπαμε χθες το βράδυ, και αύριο θα τα θυμηθούμε μαζί με τους φίλους μας."
    }
}

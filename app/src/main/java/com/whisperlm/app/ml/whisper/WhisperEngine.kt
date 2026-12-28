package com.whisperlm.app.ml.whisper

import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.domain.Heard
import com.whisperlm.app.ml.NativeRuntime
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class NoModelException(message: String) : Complaint(message)

/**
 * Writes down what is said in a recording, with whichever hearing model is active:
 * Cohere Transcribe 2 or Whisper. One recording at a time, on its own thread.
 */
@Singleton
class WhisperEngine @Inject constructor(
    private val runtime: NativeRuntime,
    private val store: ModelStore,
    private val files: AppFiles,
) {
    private val dispatcher = Executors.newSingleThreadExecutor { Thread(it, "mneme-whisper") }.asCoroutineDispatcher()
    private var loaded: File? = null

    /** Every piece of work has its own number, so that a wish to stop reaches that work and no other. */
    private val tickets = AtomicLong()

    interface Listener {
        fun onProgress(fraction: Float)
        fun onSegment(segment: TranscriptSegment)

        /** Not a word was understood: all of the recording is listened to once more, from the start. */
        fun onAgain() {}
    }

    /**
     * @param language "el", "en", ... or "" to recognise it
     * @param names people who may be mentioned: they are words that exist, whatever the dictionary says
     */
    suspend fun transcribe(audio: File, language: String, names: List<String>, listener: Listener): Transcript =
        cancellable { ticket ->
            ensureLoaded()
            // Reading a large model takes half a minute, and somebody may have changed their mind.
            ensureActive()
            val segments = ArrayList<TranscriptSegment>()
            val speech = ArrayList<LongRange>()
            var heard: Heard? = null
            val detected = WhisperNative.nativeTranscribe(
                audio.path.toByteArray(), files.bundled("models", VAD).path.toByteArray(),
                LEXICON.map { files.bundled("lexicon", it).path }.joined(), language.toByteArray(), names.joined(), ticket,
                object : WhisperNative.Listener {
                    override fun onProgress(fraction: Float) = listener.onProgress(fraction)

                    override fun onSpeech(spans: LongArray) {
                        for (i in spans.indices step 2) speech += spans[i]..spans[i + 1]
                    }

                    override fun onSegment(
                        startMs: Long, endMs: Long, noSpeech: Float, confidence: Float, words: ByteArray, times: LongArray, sure: FloatArray,
                    ) {
                        val parts = split(words)
                        val segment = TranscriptSegment(
                            startMs, endMs,
                            parts.mapIndexed { i, text -> Word(times[2 * i], times[2 * i + 1], text, sure[i]) },
                            noSpeech, confidence,
                        )
                        if (Hallucinations.isLikely(segment)) return
                        segments += segment
                        listener.onSegment(segment)
                    }

                    override fun onAgain() = listener.onAgain()

                    override fun onHeard(numbers: LongArray) {
                        heard = Heard.of(numbers)
                    }
                },
            )?.let { String(it) } ?: throw Complaint("Η μεταγραφή σταμάτησε από σφάλμα.")
            if (detected.isEmpty()) {
                // It was stopped. If nobody here asked for that, the half that was written is no transcript.
                ensureActive()
                throw Complaint("Η ακρόαση διακόπηκε πριν τελειώσει.")
            }
            // Only the words that were kept count: what the model makes up over a noise is thrown away above.
            Transcript(detected, segments, speech, loaded?.name.orEmpty(), heard?.copy(words = segments.sumOf { it.words.size }))
        }

    suspend fun unload() = withContext(dispatcher) {
        if (loaded != null) WhisperNative.nativeUnload()
        loaded = null
    }

    private suspend fun ensureLoaded() {
        val file = store.active(ModelKind.Speech)
            ?: throw NoModelException("Δεν έχει οριστεί μοντέλο ακοής.")
        if (loaded == file) return
        if (!runtime.available) throw Complaint("Ο επεξεργαστής αυτής της συσκευής δεν υποστηρίζεται.")
        loaded = null
        if (!WhisperNative.nativeLoad(file.path.toByteArray())) {
            throw Complaint("Το μοντέλο ακοής δεν διαβάζεται. Ίσως δεν κατέβηκε ολόκληρο.")
        }
        loaded = file
    }

    /**
     * Runs native work that stops at once when the coroutine is cancelled. The wish to stop
     * carries the ticket of the work: it is kept when it comes before the engine has begun,
     * and it cannot stop the work that comes next.
     */
    private suspend fun <T> cancellable(block: suspend CoroutineScope.(ticket: Long) -> T): T = withContext(dispatcher) {
        val ticket = tickets.incrementAndGet()
        val finished = AtomicBoolean()
        val watcher = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get() && runtime.available) WhisperNative.nativeCancel(ticket)
            }
        }
        try {
            block(ticket).also { ensureActive() }
        } finally {
            finished.set(true)
            watcher.cancel()
        }
    }

    private fun List<String>.joined(): ByteArray = joinToString(Char(SEPARATOR.toInt()).toString()).toByteArray()

    /** Splits at U+001F before decoding: the bytes of one letter may never be separated. */
    private fun split(bytes: ByteArray): List<String> {
        val out = ArrayList<String>()
        var start = 0
        for (i in 0..bytes.size) {
            if (i == bytes.size || bytes[i] == SEPARATOR) {
                out += String(bytes, start, i - start, Charsets.UTF_8)
                start = i + 1
            }
        }
        return out
    }

    private companion object {
        const val VAD = "silero-vad.bin"
        val LEXICON = listOf("el-words.bin", "el-spoken.bin")
        const val SEPARATOR: Byte = 0x1F
    }
}

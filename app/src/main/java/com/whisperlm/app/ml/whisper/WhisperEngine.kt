package com.whisperlm.app.ml.whisper

import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.WorkClock
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.domain.Heard
import com.whisperlm.app.domain.Trial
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

/** The hearing model is to blame, and not the recording: its file cannot be read, or what comes out of it are no numbers. The [end] says which. */
class DeadModelException(message: String, val end: Trial.End, reason: String = "") : Complaint(message, reason)

/**
 * Writes down what is said in a recording, with the hearing model that is active or with
 * another one: Cohere Transcribe 2 or Whisper. One recording at a time, on its own thread.
 */
@Singleton
class WhisperEngine @Inject constructor(
    private val runtime: NativeRuntime,
    private val store: ModelStore,
    private val files: AppFiles,
    private val notes: EarNotes,
) {
    private val dispatcher = Executors.newSingleThreadExecutor { Thread(it, "mneme-whisper") }.asCoroutineDispatcher()
    private var loaded: File? = null

    /** When the [loaded] file was written: another one may take its place, under its name. */
    private var stamp = 0L

    /** Whether it was loaded in the light way, see [WhisperNative.nativeLoad]. */
    private var lightly = false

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
     * @param model the file of the hearing model that is to listen; null for the one in use
     * @param doubts also hand out how else it could have read what it was not sure of
     * @param pieces where the sound is cut already, as pairs of begin and end in samples: each piece is heard by itself
     * @param light in which of the two ways the model is to work; null for the one that its trial speaks for
     */
    suspend fun transcribe(
        audio: File, language: String, names: List<String>, listener: Listener, model: File? = null, doubts: Boolean = false,
        pieces: LongArray = LongArray(0), light: Boolean? = null,
    ): Transcript =
        cancellable { ticket ->
            val file = model ?: store.active(ModelKind.Speech) ?: throw NoModelException("Δεν έχει οριστεί μοντέλο ακοής.")
            ensureLoaded(file, light ?: (notes.of(file.name).trial?.goesLight(sharp = true) == true))
            // Reading a large model takes half a minute, and somebody may have changed their mind.
            ensureActive()
            val readings = Readings()
            val speech = ArrayList<LongRange>()
            var heard: Heard? = null
            // The one who is told how far it is may hold the work up, to leave the processor to somebody else. That is not time the model took.
            val clock = WorkClock()
            val detected = WhisperNative.nativeTranscribe(
                audio.path.toByteArray(), files.bundled("models", VAD).path.toByteArray(),
                LEXICON.map { files.bundled("lexicon", it).path }.joined(), language.toByteArray(), names.joined(), pieces, doubts, ticket,
                object : WhisperNative.Listener {
                    override fun onProgress(fraction: Float) {
                        clock.pause()
                        listener.onProgress(fraction)
                        clock.resume()
                    }

                    override fun onSpeech(spans: LongArray) {
                        for (i in spans.indices step 2) speech += spans[i]..spans[i + 1]
                    }

                    override fun onSegment(
                        startMs: Long, endMs: Long, noSpeech: Float, confidence: Float, words: ByteArray, times: LongArray, sure: FloatArray, strange: BooleanArray,
                        piece: Int, reading: Int, score: Float,
                    ) {
                        val parts = split(words)
                        val segment = TranscriptSegment(
                            startMs, endMs,
                            parts.mapIndexed { i, text -> Word(times[2 * i], times[2 * i + 1], text, sure[i], strange[i]) },
                            noSpeech, confidence,
                        )
                        if (Hallucinations.isLikely(segment)) return
                        readings.add(segment, piece, reading, score)
                        if (reading == 0) listener.onSegment(segment)
                    }

                    override fun onAgain() = listener.onAgain()

                    override fun onHeard(numbers: LongArray) {
                        heard = Heard.of(numbers)
                    }
                },
            )?.let { String(it) } ?: throw Complaint("Η μεταγραφή σταμάτησε από σφάλμα.", "nothing came back")
            if (detected.isEmpty()) {
                // It was stopped. If nobody here asked for that, the half that was written is no transcript.
                ensureActive()
                throw Complaint("Η ακρόαση διακόπηκε πριν τελειώσει.")
            }
            if (detected.startsWith(FAILED)) {
                val reason = detected.removePrefix(FAILED)
                when (reason.substringBefore(':')) {
                    "numbers" -> throw DeadModelException("Το μοντέλο ακοής χάλασε πάνω στη δουλειά: βγάζει αριθμούς που δεν είναι αριθμοί.", Trial.End.Broken, reason)
                    "memory" -> throw Complaint(NO_ROOM, reason)
                    else -> throw Complaint("Η μεταγραφή σταμάτησε από σφάλμα.", reason)
                }
            }
            clock.pause()
            // Only the words that were kept count: what the model makes up over a noise is thrown away above.
            val segments = readings.segments
            Transcript(detected, segments, speech, loaded?.name.orEmpty(), heard?.copy(words = segments.sumOf { it.words.size }, wordsMs = clock.ms), readings.doubts())
        }

    suspend fun unload() = withContext(dispatcher) {
        if (loaded != null) WhisperNative.nativeUnload()
        loaded = null
    }

    private fun ensureLoaded(file: File, light: Boolean) {
        val now = file.lastModified()
        if (loaded == file && stamp == now && lightly == light) return
        if (!runtime.available) throw Complaint(WRONG_CPU, "cpu: no library for it")
        loaded = null
        val reason = WhisperNative.nativeLoad(file.path.toByteArray(), light)?.let { String(it) }
        when (reason?.substringBefore(':')) {
            null -> Unit
            "memory" -> throw Complaint(NO_ROOM, reason)
            "cpu" -> throw Complaint(WRONG_CPU, reason)
            "cut" -> throw DeadModelException("Το αρχείο του μοντέλου ακοής δεν έχει κατέβει ολόκληρο.", Trial.End.Unreadable, reason)
            "foreign" -> throw DeadModelException("Το μοντέλο ακοής είναι γραμμένο για άλλο πρόγραμμα ή άλλη έκδοση.", Trial.End.Foreign, reason)
            else -> throw DeadModelException("Το μοντέλο ακοής δεν διαβάζεται.", Trial.End.Unreadable, reason)
        }
        loaded = file
        stamp = now
        lightly = light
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

        /** In place of a language, and the reason comes behind it. */
        const val FAILED = "!"

        const val WRONG_CPU = "Ο επεξεργαστής αυτής της συσκευής δεν υποστηρίζεται."
        const val NO_ROOM = "Δεν φτάνει η μνήμη του κινητού για το μοντέλο ακοής. Κλείσε άλλες εφαρμογές και δοκίμασε ξανά, ή διάλεξε ένα μικρότερο."
    }
}

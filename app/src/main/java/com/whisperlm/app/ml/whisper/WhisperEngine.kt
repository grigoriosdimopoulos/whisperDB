package com.whisperlm.app.ml.whisper

import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.ml.NativeRuntime
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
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

    interface Listener {
        fun onProgress(fraction: Float)
        fun onSegment(segment: TranscriptSegment)
    }

    /**
     * @param language "el", "en", ... or "" to recognise it
     * @param names people who may be mentioned: they are words that exist, whatever the dictionary says
     */
    suspend fun transcribe(audio: File, language: String, names: List<String>, listener: Listener): Transcript =
        cancellable {
            ensureLoaded()
            val segments = ArrayList<TranscriptSegment>()
            val speech = ArrayList<LongRange>()
            val detected = WhisperNative.nativeTranscribe(
                audio.path.toByteArray(), files.bundled("models", VAD).path.toByteArray(),
                LEXICON.map { files.bundled("lexicon", it).path }.joined(), language.toByteArray(), names.joined(),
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
                },
            )?.let { String(it) } ?: throw Complaint("Η μεταγραφή σταμάτησε από σφάλμα.")
            Transcript(detected, segments, speech, loaded?.name.orEmpty())
        }

    /** Where somebody talks, without writing down what they say. Needs no whisper model. */
    suspend fun detectSpeech(audio: File): List<LongRange> = cancellable {
        if (!runtime.available) throw Complaint("Ο επεξεργαστής αυτής της συσκευής δεν υποστηρίζεται.")
        val spans = WhisperNative.nativeDetectSpeech(audio.path.toByteArray(), files.bundled("models", VAD).path.toByteArray())
            ?: throw Complaint("Η ηχογράφηση δεν διαβάζεται.")
        (spans.indices step 2).map { spans[it]..spans[it + 1] }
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

    /** Runs native work that stops at once when the coroutine is cancelled. */
    private suspend fun <T> cancellable(block: suspend () -> T): T = withContext(dispatcher) {
        val finished = AtomicBoolean()
        val watcher = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get() && runtime.available) WhisperNative.nativeCancel()
            }
        }
        try {
            block().also { ensureActive() }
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

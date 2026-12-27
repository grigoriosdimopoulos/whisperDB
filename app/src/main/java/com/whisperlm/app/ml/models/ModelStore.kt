package com.whisperlm.app.ml.models

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.AppSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

enum class ModelKind { Speech, Chat }

/** @param sharp for hearing: it also understands voices from further away, and looks words up in the dictionary */
data class ModelFile(val kind: ModelKind, val file: File, val active: Boolean, val sharp: Boolean = false) {
    val name: String get() = file.name
    val sizeBytes: Long get() = file.length()
}

/** How well the app hears the language that is spoken. */
enum class Ear {
    /** There is no hearing model. */
    None,

    /** It hears, but there is something much better. */
    Dull,
    Sharp;

    companion object {
        fun of(models: List<ModelFile>, language: String): Ear {
            val active = models.firstOrNull { it.kind == ModelKind.Speech && it.active } ?: return None
            return if (active.sharp || language !in Recommended.SHARP_LANGUAGES) Sharp else Dull
        }
    }
}

class WrongFileException(message: String) : Complaint(message)

/** The large models the person brings: copies them in, checks them, remembers which one is in use. */
@Singleton
class ModelStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val files: AppFiles,
    private val settings: AppSettings,
) {
    private val revision = MutableStateFlow(0)

    val models: Flow<List<ModelFile>> = combine(revision, settings.settings) { _, s ->
        ModelKind.entries.flatMap { kind ->
            val active = if (kind == ModelKind.Speech) s.whisperModel else s.chatModel
            folder(kind).listFiles().orEmpty()
                .filter { it.isFile && !it.name.endsWith(PART) }
                .sortedBy { it.name.lowercase() }
                .map { ModelFile(kind, it, it.name == active, kind == ModelKind.Speech && isSharp(it)) }
        }
    }.flowOn(Dispatchers.IO)

    suspend fun active(kind: ModelKind): File? = models.first().firstOrNull { it.kind == kind && it.active }?.file

    /**
     * Copies a chosen file into the app and makes it the active model of its kind.
     * Which kind it is, is read from the file itself and not from its name.
     */
    suspend fun add(uri: Uri, expected: ModelKind?, onProgress: (Float) -> Unit): ModelFile = withContext(Dispatchers.IO) {
        val (given, size) = describe(uri)
        val head = ByteArray(HEAD)
        open(uri).use { input ->
            var n = 0
            while (n < HEAD) {
                val r = input.read(head, n, HEAD - n)
                if (r < 0) break
                n += r
            }
        }
        val kind = kindOf(head) ?: throw WrongFileException(
            if (speechModelOfOthers(head)) {
                "Αυτό το μοντέλο ακοής δεν το ξέρω. Ξέρω το Cohere Transcribe 2 (.gguf) και το Whisper (ggml-….bin)."
            } else {
                "Αυτό το αρχείο δεν είναι μοντέλο που μπορώ να διαβάσω. Χρειάζομαι ένα από αυτά που προτείνω, ή άλλο αρχείο .gguf για τη συνομιλία."
            },
        )
        if (expected != null && kind != expected) {
            throw WrongFileException(
                if (kind == ModelKind.Chat) {
                    "Αυτό είναι μοντέλο συνομιλίας. Εδώ χρειάζεται μοντέλο ακοής, όπως το Cohere Transcribe 2."
                } else {
                    "Αυτό είναι μοντέλο ακοής. Εδώ χρειάζεται μοντέλο συνομιλίας, όπως το Gemma."
                },
            )
        }
        val folder = folder(kind)
        if (size > 0 && folder.usableSpace < size + RESERVE) {
            throw Complaint("Δεν υπάρχει αρκετός χώρος: χρειάζονται ${gigabytes(size)} ελεύθερα.")
        }

        // Some browsers give files another ending.
        val name = if (isGguf(head) && !given.endsWith(GGUF)) given + GGUF else given
        val target = File(folder, name)
        val part = File(folder, name + PART)
        try {
            open(uri).use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 20)
                    var copied = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        copied += n
                        if (size > 0) onProgress((copied.toFloat() / size).coerceAtMost(1f))
                    }
                    if (size > 0 && copied != size) throw Complaint("Το αρχείο δεν αντιγράφηκε ολόκληρο. Δοκίμασε ξανά.")
                }
            }
            target.delete()
            if (!part.renameTo(target)) throw Complaint("Το αρχείο δεν μπόρεσε να αποθηκευτεί.")
        } finally {
            part.delete()
        }
        activate(kind, target.name)
        revision.value++
        ModelFile(kind, target, true, kind == ModelKind.Speech && isSharp(target))
    }

    suspend fun activate(kind: ModelKind, name: String?) = when (kind) {
        ModelKind.Speech -> settings.setWhisperModel(name)
        ModelKind.Chat -> settings.setChatModel(name)
    }

    suspend fun delete(model: ModelFile) = withContext(Dispatchers.IO) {
        model.file.delete()
        if (model.active) {
            activate(model.kind, folder(model.kind).listFiles().orEmpty().firstOrNull { !it.name.endsWith(PART) }?.name)
        }
        if (model.kind == ModelKind.Chat) settings.setTuning(model.name, null)
        revision.value++
    }

    /** Leftovers of a copy that was interrupted. */
    suspend fun cleanUp() = withContext(Dispatchers.IO) {
        ModelKind.entries.forEach { kind -> folder(kind).listFiles().orEmpty().filter { it.name.endsWith(PART) }.forEach(File::delete) }
    }

    private fun folder(kind: ModelKind): File =
        File(files.models, if (kind == ModelKind.Speech) "speech" else "chat").apply { mkdirs() }

    private fun open(uri: Uri) = context.contentResolver.openInputStream(uri) ?: throw Complaint("Το αρχείο δεν ανοίγει.")

    private fun describe(uri: Uri): Pair<String, Long> {
        var name: String? = null
        var size = 0L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) {
                    name = it.getString(0)
                    size = if (it.isNull(1)) 0 else it.getLong(1)
                }
            }
        }
        val clean = (name ?: uri.lastPathSegment ?: "model").substringAfterLast('/').replace(Regex("[^\\w.\\-+ ]"), "_")
        return clean.ifBlank { "model" } to size
    }

    companion object {
        private const val PART = ".part"
        private const val GGUF = ".gguf"
        private const val HEAD = 8192
        private const val COHERE = "cohere_v2"
        private const val RESERVE = 200L shl 20

        /** Counts in thousands, like download pages and the settings of the phone. */
        fun gigabytes(bytes: Long): String =
            if (bytes >= 999_500_000) String.format(Locale.forLanguageTag("el"), "%.1f GB", bytes / 1e9) else "${(bytes / 1e6).roundToInt()} MB"

        /** Recognises a model by its first bytes. */
        fun kindOf(head: ByteArray): ModelKind? {
            if (head.size < 16) return null
            if (isGguf(head)) {
                return when {
                    architecture(head) == COHERE -> ModelKind.Speech
                    speechModelOfOthers(head) -> null
                    else -> ModelKind.Chat
                }
            }
            // whisper.cpp files start with the number 0x67676d6c, then the size of the vocabulary (51864, 51865, 51866).
            if (int(head, 0) == 0x67676d6c && int(head, 4) in 51_000..53_000) return ModelKind.Speech
            return null
        }

        /** Whether this hearing model is one of the new kind. */
        private fun isSharp(file: File): Boolean = runCatching {
            val head = ByteArray(512)
            val n = file.inputStream().use { it.read(head) }
            isGguf(head) && architecture(head.copyOf(n)) == COHERE
        }.getOrDefault(false)

        private fun isGguf(head: ByteArray) = String(head, 0, 4, Charsets.ISO_8859_1) == "GGUF"

        /** The same for a model that may be gone by now. The files of Whisper end in .bin. */
        fun wasSharp(name: String): Boolean = name.endsWith(GGUF)

        /** Speech models for the program transcribe.cpp say so near the beginning. */
        private fun speechModelOfOthers(head: ByteArray): Boolean =
            isGguf(head) && architecture(head) != COHERE && "stt.variant" in String(head, Charsets.ISO_8859_1)

        /** The kind of network, which a GGUF file names before anything else. */
        private fun architecture(head: ByteArray): String {
            val text = String(head, Charsets.ISO_8859_1)
            val key = "general.architecture"
            val at = text.indexOf(key) + key.length // then: the type of the value, its length in eight bytes, the value
            if (at < key.length || at + 12 > head.size) return ""
            val length = int(head, at + 4).coerceIn(0, 64)
            return text.substring(at + 12, (at + 12 + length).coerceAtMost(text.length))
        }

        private fun int(bytes: ByteArray, at: Int): Int =
            (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8) or
                ((bytes[at + 2].toInt() and 0xFF) shl 16) or (bytes[at + 3].toInt() shl 24)
    }
}

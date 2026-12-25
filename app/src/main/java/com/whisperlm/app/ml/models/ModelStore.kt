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

data class ModelFile(val kind: ModelKind, val file: File, val active: Boolean) {
    val name: String get() = file.name
    val sizeBytes: Long get() = file.length()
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
                .map { ModelFile(kind, it, it.name == active) }
        }
    }.flowOn(Dispatchers.IO)

    suspend fun active(kind: ModelKind): File? = models.first().firstOrNull { it.kind == kind && it.active }?.file

    /**
     * Copies a chosen file into the app and makes it the active model of its kind.
     * Which kind it is, is read from the file itself and not from its name.
     */
    suspend fun add(uri: Uri, expected: ModelKind?, onProgress: (Float) -> Unit): ModelFile = withContext(Dispatchers.IO) {
        val (name, size) = describe(uri)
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
            "Αυτό το αρχείο δεν είναι μοντέλο που μπορώ να διαβάσω. Χρειάζομαι αρχείο .gguf για τη συνομιλία " +
                "ή αρχείο ggml .bin του Whisper για την ακοή.",
        )
        if (expected != null && kind != expected) {
            throw WrongFileException(
                if (kind == ModelKind.Chat) {
                    "Αυτό είναι μοντέλο συνομιλίας (.gguf). Εδώ χρειάζεται μοντέλο ακοής: ggml-….bin του Whisper."
                } else {
                    "Αυτό είναι μοντέλο ακοής του Whisper. Εδώ χρειάζεται μοντέλο συνομιλίας: ένα αρχείο .gguf."
                },
            )
        }
        val folder = folder(kind)
        if (size > 0 && folder.usableSpace < size + RESERVE) {
            throw Complaint("Δεν υπάρχει αρκετός χώρος: χρειάζονται ${gigabytes(size)} ελεύθερα.")
        }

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
        ModelFile(kind, target, true)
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
        private const val HEAD = 64
        private const val RESERVE = 200L shl 20

        /** Counts in thousands, like download pages and the settings of the phone. */
        fun gigabytes(bytes: Long): String =
            if (bytes >= 999_500_000) String.format(Locale.forLanguageTag("el"), "%.1f GB", bytes / 1e9) else "${(bytes / 1e6).roundToInt()} MB"

        /** Recognises a model by its first bytes. */
        fun kindOf(head: ByteArray): ModelKind? {
            if (head.size < 16) return null
            if (String(head, 0, 4, Charsets.ISO_8859_1) == "GGUF") return ModelKind.Chat
            // whisper.cpp files start with the number 0x67676d6c, then the size of the vocabulary (51864, 51865, 51866).
            val int = { at: Int ->
                (head[at].toInt() and 0xFF) or ((head[at + 1].toInt() and 0xFF) shl 8) or
                    ((head[at + 2].toInt() and 0xFF) shl 16) or (head[at + 3].toInt() shl 24)
            }
            if (int(0) == 0x67676d6c && int(4) in 51_000..53_000) return ModelKind.Speech
            return null
        }
    }
}

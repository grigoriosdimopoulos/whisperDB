package com.whisperlm.app.ml.models

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.processing.capable
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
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

/**
 * A model that has just come in.
 *
 * @param condition null for a file that the app does not know
 * @param mended how many of its pieces were wrong, and right in the copy that was here before
 */
data class Arrival(val model: ModelFile, val condition: Condition? = null, val mended: Int = 0)

/**
 * A file that somebody has chosen, open to be read once.
 *
 * @param name what it is called, as the app would store it
 * @param size how many bytes it has, 0 when nobody says
 */
class Chosen(val name: String, val size: Long, val content: InputStream)

/** The large models the person brings: copies them in, checks them, remembers which one is in use. */
@Singleton
class ModelStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val files: AppFiles,
    private val settings: AppSettings,
    private val notes: EarNotes,
) {
    private val revision = MutableStateFlow(0)

    /** How the files look that the app suggests, and two more of the same models. */
    internal var prints: List<Fingerprint>
        get() = known ?: Fingerprint.read(context.assets.open("pieces.txt").use { it.reader().readText() }).also { known = it }
        set(value) { known = value }
    private var known: List<Fingerprint>? = null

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

    /** The minds that think about a question together: first the ones that think along, and last the one in use. Empty when none is. */
    val minds: Flow<List<ModelFile>> = combine(models, settings.settings) { all, chosen ->
        val own = all.filter { it.kind == ModelKind.Chat }
        val last = own.firstOrNull { it.active } ?: return@combine emptyList()
        own.filter { !it.active && it.name in chosen.minds }.take(MOST_MINDS - 1) + last
    }

    suspend fun minds(): List<ModelFile> = minds.first()

    suspend fun thinkAlong(name: String, thinks: Boolean) = settings.setMind(name, thinks)

    private val choices = ModelKind.entries.associateWith { AtomicInteger() }

    /** How often somebody has chosen a model of each kind so far. What is asked for now is newer than all of these, and older than whatever is chosen from here on. */
    fun choices(): Map<ModelKind, Int> = choices.mapValues { it.value.get() }

    /** Somebody has touched this model to use it. */
    suspend fun choose(model: ModelFile) {
        choices.getValue(model.kind).incrementAndGet()
        if (!model.active) activate(model.kind, model.name)
    }

    /**
     * Copies a chosen file into the app and makes it the active model of its kind. One that was damaged on its way to
     * the phone takes the pieces that are wrong from an older copy, where they are right there. What is still wrong
     * then does not come into use by itself, as long as there is another model. Neither does one in whose place somebody
     * has chosen another while it was on its way: [asked] is what [choices] said when it was asked for.
     * Which kind it is, is read from the file itself and not from its name.
     */
    suspend fun add(uri: Uri, expected: ModelKind?, asked: Map<ModelKind, Int> = choices(), onProgress: (Float) -> Unit): Arrival = add(open(uri), expected, asked, onProgress)

    /** The same for a file that is open already. It is closed afterwards, whatever comes of it. */
    suspend fun add(chosen: Chosen, expected: ModelKind?, asked: Map<ModelKind, Int> = choices(), onProgress: (Float) -> Unit): Arrival =
        withContext(Dispatchers.IO) { chosen.content.use { take(it, chosen.name, chosen.size, expected, asked, onProgress) } }

    private suspend fun take(input: InputStream, given: String, size: Long, expected: ModelKind?, asked: Map<ModelKind, Int>, onProgress: (Float) -> Unit): Arrival {
        val head = ByteArray(HEAD)
        var begun = 0
        while (begun < HEAD) {
            val n = input.read(head, begun, HEAD - begun)
            if (n < 0) break
            begun += n
        }
        val kind = kindOf(head) ?: throw WrongFileException(refusal(head))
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
        val free = folder.usableSpace
        if (size > 0 && free < size + RESERVE) {
            // Whoever brings a model once more wants to use it, and there is no need for two of the same.
            alike(File(folder, nameFor(given, kind, isGguf(head), size)), size, head)?.let { here ->
                activate(kind, here.name)
                return Arrival(ModelFile(kind, here, true, kind == ModelKind.Speech && isSharp(here)))
            }
            throw Complaint("Δεν χωράει: το ${Recommended.title(given, size)} θέλει ${gigabytes(size + RESERVE)} ελεύθερα, και στο κινητό υπάρχουν ${gigabytes(free)}. Σβήσε από εδώ ένα μοντέλο που δεν χρειάζεσαι, ή κάτι άλλο από το κινητό.")
        }

        val part = File(folder, given + PART)
        val target: File
        var condition: Condition?
        var mended = 0
        try {
            val marks = Marks()
            part.outputStream().use { output ->
                output.write(head, 0, begun)
                marks.add(head, begun)
                val buffer = ByteArray(1 shl 20)
                var copied = begun.toLong()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    marks.add(buffer, n)
                    copied += n
                    if (size > 0) {
                        onProgress((copied.toFloat() / size).coerceAtMost(1f))
                        // The first piece tells which file it is, and that is enough to know that a part of it is missing.
                        printOf(marks.first)?.let { refuseHalf(size, it) }
                    }
                }
                if (size > 0 && copied != size) throw Complaint("Το ${Recommended.title(given, size)} δεν αντιγράφηκε ολόκληρο. Δοκίμασε ξανά.")
                output.fd.sync()
            }
            val found = marks.all()
            val print = printOf(marks.first) ?: printOf(plainName(given, isGguf(head)), part.length())
            print?.let { refuseHalf(part.length(), it) }
            condition = print?.compare(found)
            if (print != null && condition != null && condition.hurt.isNotEmpty()) {
                val older = folder.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(PART) }
                val wrong = condition.hurt.filterNot { piece ->
                    currentCoroutineContext().ensureActive()
                    older.any { print.mend(part, it, piece) }
                }
                mended = condition.hurt.size - wrong.size
                condition = condition.copy(hurt = wrong)
            }
            target = File(folder, print?.name?.takeIf { condition != null } ?: nameFor(given, kind, isGguf(head), part.length()))
            val same = target.length() == part.length() // 0 when there was none
            target.delete()
            if (!part.renameTo(target)) throw Complaint("Το αρχείο δεν μπόρεσε να αποθηκευτεί.")
            // What was noted about a file is not true of another that comes under its name. How fast it is depends on its size alone.
            if (kind == ModelKind.Speech) runCatching { notes.forget(target.name, pace = !same) } else settings.setHurt(target.name, condition?.hurt?.size ?: 0, condition?.pieces ?: 0)
        } catch (e: IOException) {
            // There was room for it when it began. But a browser may have been filling the phone at the same time.
            if (e is Complaint || folder.usableSpace > RESERVE) throw e
            throw Complaint("Ο χώρος του κινητού γέμισε όσο αντέγραφα το ${Recommended.title(given, size)}. Σβήσε από εδώ ένα μοντέλο που δεν χρειάζεσαι, ή κάτι άλλο από το κινητό, και διάλεξέ το ξανά.")
        } finally {
            part.delete()
        }
        val latest = asked.getValue(kind) == choices.getValue(kind).get()
        if (condition?.hurt.isNullOrEmpty() && latest || active(kind) == null) activate(kind, target.name)
        revision.value++
        return Arrival(ModelFile(kind, target, active(kind) == target, kind == ModelKind.Speech && isSharp(target)), condition, mended)
    }

    /**
     * Looks at every byte of a model that is here, which takes a second or two for a gigabyte. Null when nobody knows
     * how they should be: the app knows only the files that it suggests.
     */
    suspend fun inspect(model: ModelFile, onProgress: (Float) -> Unit = {}): Condition? = withContext(Dispatchers.IO) {
        val size = model.sizeBytes
        val byName = printOf(model.name, size)
        val marks = Marks()
        model.file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            var read = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                marks.add(buffer, n)
                read += n
                if (byName == null && marks.first != null && printOf(marks.first) == null) return@withContext null
                if (size > 0) onProgress((read.toFloat() / size).coerceAtMost(1f))
            }
        }
        val found = marks.all()
        (printOf(marks.first) ?: byName)?.compare(found)
    }

    /** The one that is [here], if it is as long as the other and begins like it, and nothing in it has been found to be wrong. */
    private suspend fun alike(here: File, size: Long, head: ByteArray): File? = here.takeIf {
        it.length() == size && (notes.of(it.name).trial?.hurt ?: 0) == 0 && it.name !in settings.hurts.first() &&
            it.inputStream().use { input -> ByteArray(head.size).also { own -> input.read(own) }.contentEquals(head) }
    }

    /** The known file that begins like this. */
    private fun printOf(first: Long?): Fingerprint? = first?.let { mark -> prints.firstOrNull { it.first == mark } }

    /** The same for a file whose first piece is wrong, from what else is known about it. */
    private fun printOf(name: String, bytes: Long): Fingerprint? = prints.firstOrNull { it.bytes == bytes && Recommended.named(name, it.name) }

    private fun refuseHalf(bytes: Long, whole: Fingerprint) {
        if (bytes >= whole.bytes) return
        throw Complaint(
            "Το αρχείο του ${Recommended.title(whole.name, whole.bytes)} δεν έχει κατέβει ολόκληρο, μόνο το ${bytes * 100 / whole.bytes}% του. " +
                "Αν η λήψη τρέχει ακόμα, περίμενε να τελειώσει. Αλλιώς κατέβασέ το ξανά.",
        )
    }

    suspend fun activate(kind: ModelKind, name: String?) = when (kind) {
        ModelKind.Speech -> settings.setWhisperModel(name)
        ModelKind.Chat -> settings.setChatModel(name)
    }

    suspend fun delete(model: ModelFile) = withContext(Dispatchers.IO) {
        model.file.delete()
        // Asked now: another may have come into use since the person was asked.
        val now = settings.current()
        if (model.name == if (model.kind == ModelKind.Speech) now.whisperModel else now.chatModel) {
            val left = folder(model.kind).listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(PART) }
                .map { ModelFile(model.kind, it, false, model.kind == ModelKind.Speech && isSharp(it)) }
            // A hearing model of which this phone has noted that it does not work here comes into use only when there is no other.
            val fit = if (model.kind == ModelKind.Speech) capable(left, notes.all.first()) else left
            activate(model.kind, (successor(fit, now.language) ?: successor(left, now.language))?.name)
        }
        revision.value++
        // What this phone measured was measured of this file: one that comes later under its name may be another.
        if (model.kind == ModelKind.Chat) {
            settings.setTuning(model.name, null)
            settings.setSpares(model.name, false)
            settings.setHurt(model.name, 0, 0)
        } else {
            notes.forget(model.name)
        }
        // Nor has anybody asked that one to listen or to think along.
        if (model.kind == ModelKind.Speech && model.name in now.council) settings.setCouncil(model.name, false)
        if (model.kind == ModelKind.Chat) settings.setMind(model.name, false)
    }

    /** Leftovers of a copy that was interrupted [before] this start of the app. One that has begun since is none. */
    suspend fun cleanUp(before: Long = Long.MAX_VALUE) = withContext(Dispatchers.IO) {
        ModelKind.entries.forEach { kind -> folder(kind).listFiles().orEmpty().filter { it.name.endsWith(PART) && it.lastModified() < before }.forEach(File::delete) }
    }

    /** Whether the app may still read a file that somebody has chosen some time ago. */
    suspend fun readable(uri: Uri): Boolean = runCatching { open(uri).content.close() }.isSuccess

    /** How much room there is for models, in bytes. */
    val free: Long get() = files.models.usableSpace

    private fun folder(kind: ModelKind): File =
        File(files.models, if (kind == ModelKind.Speech) "speech" else "chat").apply { mkdirs() }

    /** Opens a file that somebody has chosen. Whoever calls this hands it on to [add], or closes it. */
    suspend fun open(uri: Uri): Chosen = withContext(Dispatchers.IO) {
        val (name, size) = describe(uri)
        Chosen(name, size, context.contentResolver.openInputStream(uri) ?: throw Complaint("Το αρχείο δεν ανοίγει."))
    }

    /** What to call a file that somebody has chosen, null when whoever keeps it does not say. It is not opened for that. */
    suspend fun title(uri: Uri): String? = withContext(Dispatchers.IO) { ask(uri).let { (name, size) -> name?.let { Recommended.title(clean(it), size) } } }

    private fun describe(uri: Uri): Pair<String, Long> = ask(uri).let { (name, size) -> clean(name ?: uri.lastPathSegment ?: "model") to size }

    private fun clean(name: String): String = name.substringAfterLast('/').replace(Regex("[^\\w.\\-+ ]"), "_").ifBlank { "model" }

    /** What whoever keeps the file says about it: its name, null when they do not, and its size, 0 when they do not. */
    private fun ask(uri: Uri): Pair<String?, Long> {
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
        return name to size
    }

    companion object {
        private const val PART = ".part"

        /** Each of them takes its time, one after the other. */
        const val MOST_MINDS = 3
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
                    isOurs(head) -> ModelKind.Speech
                    saysNothing(head) || halfOfAModel(head) || speechModelOfOthers(head) -> null
                    else -> ModelKind.Chat
                }
            }
            // whisper.cpp files start with the number 0x67676d6c, then the size of the vocabulary (51864, 51865, 51866).
            if (int(head, 0) == 0x67676d6c && int(head, 4) in 51_000..53_000) return ModelKind.Speech
            return null
        }

        /** What to say about a file that is no model for this app. The suggestions stand on the screen where it is said. */
        internal fun refusal(head: ByteArray): String = when {
            head.size >= 16 && (halfOfAnEar(head) || speechModelOfOthers(head)) ->
                "Αυτό το μοντέλο ακοής είναι γραμμένο για άλλο πρόγραμμα και δεν μπορώ να το διαβάσω. Πάρε ένα από αυτά που προτείνω."
            head.size >= 16 && halfOfAModel(head) ->
                "Αυτό το αρχείο είναι συμπλήρωμα ενός μοντέλου και δεν δουλεύει μόνο του. Για συνομιλία διάλεξε το κύριο αρχείο του μοντέλου, για ακοή ένα από αυτά που προτείνω."
            else -> "Αυτό το αρχείο δεν είναι μοντέλο που μπορώ να διαβάσω. Χρειάζομαι ένα από αυτά που προτείνω, ή άλλο αρχείο .gguf για τη συνομιλία."
        }

        /**
         * The name a file gets in the app. Some browsers give files another ending, and some people give the files of
         * Whisper the ending of the others. And the small Cohere Transcribe says "nano" in its name: once a file is
         * gone, its name is all that is left to judge its texts by. One of the suggested models gets the name it has there.
         */
        internal fun nameFor(given: String, kind: ModelKind, gguf: Boolean, bytes: Long): String {
            val name = plainName(given, gguf)
            Recommended.known(kind, name, bytes)?.let { return it.fileName }
            val small = gguf && kind == ModelKind.Speech && bytes < Recommended.SMALL
            return if (small && "nano" !in name.lowercase()) name.removeSuffix(GGUF) + "-nano" + GGUF else name
        }

        private fun plainName(given: String, gguf: Boolean) = when {
            gguf -> if (given.endsWith(GGUF)) given else given + GGUF
            given.endsWith(GGUF) -> given.removeSuffix(GGUF) + ".bin"
            else -> given
        }

        /**
         * The model that takes over when the one in use is deleted or fails: of the hearing models one that knows the
         * [language] that is spoken, then the one that hears best, and the first by name among equals.
         */
        internal fun successor(left: List<ModelFile>, language: String = ""): ModelFile? = left.minWithOrNull(bestFirst(language))

        /** The order in which models of one kind come into question where this [language] is spoken. */
        internal fun bestFirst(language: String): Comparator<ModelFile> = compareBy<ModelFile> { it.sharp && language !in Recommended.SHARP_LANGUAGES }
            .thenBy { if (it.kind == ModelKind.Speech) Recommended.rank(it) else 0 }.thenBy { it.name.lowercase() }

        /** Whether this hearing model is one of the new kind. */
        private fun isSharp(file: File): Boolean = runCatching {
            val head = ByteArray(512)
            val n = file.inputStream().use { it.read(head) }
            isGguf(head) && architecture(head.copyOf(n)) == COHERE
        }.getOrDefault(false)

        private fun isGguf(head: ByteArray) = String(head, 0, 4, Charsets.ISO_8859_1) == "GGUF"

        /** The same for a model that may be gone by now. The files of Whisper end in .bin; an older version of the app kept what else somebody had called them. */
        fun wasSharp(name: String): Boolean = name.endsWith(GGUF) && "whisper" !in name.lowercase()

        /** The one layout of the Cohere Transcribe that is read here. Others name the same network, but not the same numbers about it. */
        private fun isOurs(head: ByteArray): Boolean = isGguf(head) && architecture(head) == COHERE && "stt.$COHERE." in String(head, Charsets.ISO_8859_1)

        /** A GGUF file without a single word about itself, as some give Whisper out. Of a chat model in several parts the later ones say at least which part they are. */
        private fun saysNothing(head: ByteArray): Boolean = head.size >= 24 && isGguf(head) && int(head, 16) == 0 && int(head, 20) == 0

        /**
         * A hearing model in a file that only another program can read. Those for transcribe.cpp say
         * "stt.variant" near the beginning. The others are known by the kind of network they name: the same
         * Cohere Transcribe is given out in several more layouts, often under the very file name of the one that
         * is read here, and without this they would pass for chat models. And every hearing model says how its
         * sound is to be prepared, which no chat model does.
         */
        private fun speechModelOfOthers(head: ByteArray): Boolean {
            if (!isGguf(head) || isOurs(head)) return false
            val network = architecture(head).lowercase()
            val text = String(head, Charsets.ISO_8859_1)
            return network == COHERE || network in HEARING_OF_OTHERS || HEARING_WORDS.any { it in network } || HEARING_KEYS.any { it in text }
        }

        /**
         * A part of a model that does nothing alone: the half that listens or looks, which llama.cpp keeps in a file of
         * its own and calls "clip", and the small helper of Gemma 4 that guesses ahead.
         */
        private fun halfOfAModel(head: ByteArray): Boolean = isGguf(head) && architecture(head).lowercase() in setOf("clip", "gemma4-assistant")

        /** The half that listens, of the Cohere Transcribe for llama.cpp: its other half cannot be read here either. */
        private fun halfOfAnEar(head: ByteArray): Boolean = halfOfAModel(head) && "cohere_asr" in String(head, Charsets.ISO_8859_1)

        /** llama.cpp, CrispASR, speech.cpp, audio.cpp, and the small helper that goes with the files for Vulkan. */
        private val HEARING_OF_OTHERS = setOf("cohere_asr_v2", "cohere-transcribe-v2", "cohere-transcribe", "audiocpp", "cohere-draft")
        private val HEARING_WORDS = listOf("transcribe", "whisper", "parakeet", "canary", "asr", "wav2vec", "moonshine")
        private val HEARING_KEYS = listOf("stt.variant", "sample_rate", "n_mels", "num_mel")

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

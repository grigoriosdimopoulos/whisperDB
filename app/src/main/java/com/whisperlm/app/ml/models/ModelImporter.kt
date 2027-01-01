package com.whisperlm.app.ml.models

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import com.whisperlm.app.core.CrashGuard
import com.whisperlm.app.core.Journal
import com.whisperlm.app.core.di.AppScope
import com.whisperlm.app.core.inWords
import com.whisperlm.app.processing.KeepAlive
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A model on its way into the app, or what became of it.
 *
 * @param fraction how far the file is that is being copied now
 * @param mended how many of its pieces were damaged and could be taken from an older copy
 * @param model the last one that has arrived, and of several minds the one that has come into use
 * @param name what to call the file that is being copied
 * @param nth which one that is, of so many
 * @param again nothing has come in, and the way on is to choose the file once more
 * @param round tells one end from the next: whoever fails twice in the same way is told so twice
 */
data class ModelImport(
    val fraction: Float, val error: String? = null, val arrived: Boolean = false, val mended: Int = 0, val model: ModelFile? = null,
    val name: String = "", val nth: Int = 1, val of: Int = 1, val again: Boolean = false, val round: Int = 0,
) {
    val copying: Boolean get() = error == null && !arrived
}

/**
 * Brings in the files that somebody has chosen, one after the other. Whatever comes of a choice is said: that the file has
 * been taken, how far it is, that it is here, or why not, also when there was no file in the choice at all.
 *
 * Gigabytes take a while. Leaving the app does not end that, and when Android ends the app all the same, the next start goes on with it.
 */
@Singleton
class ModelImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: ModelStore,
    private val keepAlive: KeepAlive,
    private val guard: CrashGuard,
    private val journal: Journal,
    @AppScope private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<ModelImport?>(null)
    val state: StateFlow<ModelImport?> = _state

    /** Models that are to be tried now: every hearing model that has just arrived, and of the minds of one choice the one that has come into use. */
    private val _arrived = MutableSharedFlow<ModelFile>(extraBufferCapacity = 8)
    val arrived: SharedFlow<ModelFile> = _arrived

    /** A file that was asked for, and what had been chosen until then, see [ModelStore.choices]. */
    private class Errand(val uri: Uri, val asked: Map<ModelKind, Int>)

    /** What is still to come. The first one is being copied. */
    private val todo = ArrayDeque<Errand>()
    private var job: Job? = null
    private val rounds = AtomicInteger()

    /** The same on the disk, and how many starts of the app have taken it up. */
    private val note = File(context.noBackupFilesDir, "bringing")
    @Volatile private var starts = 0

    /** What the app had still to bring when it came to its end the last time. */
    private val before: List<String> = runCatching { note.readLines() }.getOrDefault(emptyList())

    /** Somebody comes back from the list of files with these, or with none. */
    fun add(uris: List<Uri>) {
        if (uris.isEmpty()) {
            val told = ModelImport(0f, NOTHING_CAME, again = true, round = rounds.incrementAndGet())
            _state.update { if (it?.copying == true) it else told }
            scope.launch { journal.note("Η λίστα έκλεισε χωρίς αρχείο") }
            return
        }
        // Beyond the end of the app, where whoever keeps the file allows it.
        for (uri in uris) runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        starts = 0
        queue(uris)
    }

    private fun queue(uris: List<Uri>) {
        val asked = store.choices()
        synchronized(todo) {
            for (uri in uris) if (todo.none { it.uri == uri }) todo += Errand(uri, asked)
            if (job == null) start()
        }
        scope.launch { remember() }
    }

    /** One after the other until nothing is left. What is asked for while this comes to its end gets another round. */
    private fun start() {
        _state.value = ModelImport(0f, of = todo.size)
        val next = scope.launch(start = CoroutineStart.LAZY) { keepAlive.whileFetching { work() } }
        job = next
        next.invokeOnCompletion { cause ->
            synchronized(todo) {
                job = null
                if (cause != null) _state.value = null
                if (todo.isNotEmpty() && scope.isActive) start()
            }
        }
        next.start()
    }

    private suspend fun work() {
        val names = ArrayList<String>()
        var failure: String? = null
        // Of which models the file is damaged. Another one in the same choice may bring what is missing.
        val hurt = LinkedHashMap<String, String>()
        var mended = 0
        var done = 0
        var last: ModelFile? = null
        var mind: ModelFile? = null
        while (true) {
            val next = synchronized(todo) { todo.firstOrNull() } ?: break
            try {
                val came = bring(next, ++done)
                mended += came.mended
                last = came.model
                names += Recommended.title(came.model)
                hurt -= came.model.name
                came.condition?.let { if (it.hurt.isNotEmpty()) hurt[came.model.name] = "Το αρχείο του ${Recommended.title(came.model)} ${damaged(it.hurt.size, it.pieces)}" }
                // Of several minds only one is opened, when all are here: next to a copy it would only be in the way.
                if (came.model.kind == ModelKind.Chat) mind = came.model.takeIf { it.active } ?: mind else _arrived.emit(came.model)
            } catch (e: CancellationException) {
                mind?.let { _arrived.tryEmit(it) }
                throw e
            } catch (e: Exception) {
                // The other files may still be good.
                failure = e.inWords("Το αρχείο δεν διαβάζεται. Διάλεξέ το ξανά, και αν δεν γίνει, κατέβασέ το πάλι.")
            } finally {
                synchronized(todo) { todo.remove(next) }
                runCatching { context.contentResolver.releasePersistableUriPermission(next.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                remember()
            }
        }
        val trouble = hurt.values.lastOrNull() ?: failure
        // What did come is not to be forgotten over what did not.
        val error = if (trouble != null && names.size > hurt.size) "${names.distinct().joinToString(", ")}: αντιγράφηκε. Από τα υπόλοιπα: $trouble" else trouble
        _state.value = ModelImport(1f, error, arrived = error == null, mended, mind ?: last, again = trouble != null && hurt.isEmpty(), round = rounds.incrementAndGet())
        mind?.let { _arrived.emit(it) }
    }

    private suspend fun bring(errand: Errand, nth: Int): Arrival {
        val (given, size) = withContext(Dispatchers.IO) { store.describe(errand.uri) }
        val name = Recommended.title(given, size)
        fun show(fraction: Float) {
            _state.value = ModelImport(fraction, name = name, nth = nth, of = nth - 1 + synchronized(todo) { todo.size })
        }
        show(0f)
        val begun = SystemClock.elapsedRealtime()
        val seconds = { "${(SystemClock.elapsedRealtime() - begun) / 1000} s" }
        journal.note("Αντιγράφω ${if (given.endsWith(".gguf") || given.endsWith(".bin")) given else "αρχείο .${given.substringAfterLast('.', "?")}"}, $size bytes, ελεύθερα ${ModelStore.gigabytes(store.free)}")
        try {
            return store.add(errand.uri, null, errand.asked, ::show).also {
                journal.note("Ήρθε σε ${seconds()} ως ${it.model.name}${it.condition?.let { c -> ", λάθος ${c.hurt.size} από ${c.pieces} κομμάτια" }.orEmpty()}${if (it.model.active) ", σε χρήση" else ""}")
            }
        } catch (e: Exception) {
            journal.note("Δεν ήρθε, μετά από ${seconds()}: ${if (e is CancellationException) "ακυρώθηκε" else "$e"}")
            throw e
        }
    }

    /** Android may end the app in the middle of it. */
    private fun remember() = synchronized(note) {
        val left = synchronized(todo) { todo.map { it.uri.toString() } }
        runCatching { if (left.isEmpty()) note.delete() else note.writeText((listOf("$starts") + left).joinToString("\n")) }
    }

    /**
     * After a start of the app: what was on its way when the app came to its end goes on now. What cannot be read any more has
     * to be chosen again, and so has what has been tried in vain by several starts: it may be what ends the app.
     */
    suspend fun takeUp() = withContext(Dispatchers.IO) {
        val left = before.drop(1).filter { it.isNotBlank() }.map(Uri::parse)
        if (left.isEmpty()) return@withContext
        starts = (before.first().toIntOrNull() ?: 0) + 1
        val readable = if (starts > MOST_STARTS) emptyList() else left.filter { store.readable(it) }
        journal.note("Η αντιγραφή κόπηκε, η εφαρμογή έκλεισε (${guard.lastEnd()}). Συνεχίζω ${readable.size} από ${left.size}")
        if (readable.isNotEmpty()) {
            queue(readable)
        } else {
            remember()
            val told = ModelImport(0f, CUT_SHORT, again = true, round = rounds.incrementAndGet())
            _state.update { it ?: told }
        }
    }

    /** Nobody wants any of them any more. */
    fun cancel() {
        synchronized(todo) {
            todo.clear()
            job
        }?.cancel()
    }

    /** The person has read how it ended. */
    fun dismiss() = _state.update { if (it?.copying == false) null else it }

    private companion object {
        const val MOST_STARTS = 3
        const val NOTHING_CAME = "Δεν μου ήρθε κανένα αρχείο. Στη λίστα πάτα μία φορά πάνω στο όνομα του αρχείου. Αν απλώς σημαδευτεί με ✓, πάτα «Επιλογή» στο πάνω μέρος."
        const val CUT_SHORT = "Η αντιγραφή κόπηκε στη μέση, γιατί η εφαρμογή έκλεισε. Διάλεξε ξανά το αρχείο, και άφησε ανοιχτή την εφαρμογή ώσπου να τελειώσει."
    }
}

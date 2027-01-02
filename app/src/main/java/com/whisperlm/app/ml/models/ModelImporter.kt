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
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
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
 * @param again something has not come in, and the way on is to choose its file once more
 * @param round tells one end from the next: whoever fails twice in the same way is told so twice
 * @param call how many times files have been handed over: each time somebody looks for an answer, also while a copy is under way
 * @param names what to call all that have come in
 * @param brief what went wrong, in a few words and without a full stop, for whoever is on another page or has left the app; empty when they know already
 */
data class ModelImport(
    val fraction: Float, val error: String? = null, val arrived: Boolean = false, val mended: Int = 0, val model: ModelFile? = null,
    val name: String = "", val nth: Int = 1, val of: Int = 1, val again: Boolean = false, val round: Int = 0,
    val call: Int = 0, val names: List<String> = emptyList(), val brief: String = "",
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

    /**
     * A file that was asked for, and what had been chosen until then, see [ModelStore.choices].
     *
     * @param file the file itself as soon as it is being opened. When another app has only lent it that is at once: after somebody has left the page that it was lent to, it can no longer be opened
     */
    private class Errand(val uri: Uri, val asked: Map<ModelKind, Int>, @Volatile var file: Deferred<Chosen>?) {
        /** Nobody is going to read it any more, also when it opens only after that. */
        fun close() {
            val file = file ?: return
            file.invokeOnCompletion { if (it == null) runCatching { file.getCompleted().content.close() } }
        }
    }

    /** What is still to come. The first one is being copied. */
    private val todo = ArrayDeque<Errand>()
    private var job: Job? = null
    private val rounds = AtomicInteger()
    private val calls = AtomicInteger()

    /** The same on the disk, and how many starts of the app have taken it up. */
    private val note = File(context.noBackupFilesDir, "bringing")
    @Volatile private var starts = 0

    /** What the app had still to bring when it came to its end the last time. */
    private val before: List<String> = runCatching { note.readLines() }.getOrDefault(emptyList())

    /** How many of those cannot be read any more, as far as somebody has not handed over others since. */
    @Volatile private var gone = 0

    /** How many files have been handed over since this start of the app. */
    private val handed = AtomicInteger()

    /** Why something has not come in, until somebody has read it: the app may come to its end before they look. */
    private val unread = File(context.noBackupFilesDir, "not-brought")

    /**
     * Somebody has handed over these files, or comes back from the list without any.
     *
     * @param lent another app has handed them over, and not that list
     * @return what to say at once, null when the card says it
     */
    fun add(uris: List<Uri>, lent: Boolean = false): String? {
        if (uris.isEmpty()) {
            val told = ModelImport(0f, NOTHING_CAME, again = true, round = rounds.incrementAndGet())
            val now = _state.updateAndGet { if (it?.copying == true) it else told }
            scope.launch { journal.note("Η λίστα έκλεισε χωρίς αρχείο") }
            return NO_OTHER_CAME.takeIf { now !== told }
        }
        // Beyond the end of the app, where whoever keeps the file allows it.
        val kept = uris.filter { uri -> runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess }
        starts = 0
        // Whoever hands over a file now has seen which one is missing.
        handed.addAndGet(uris.size)
        gone = (gone - uris.size).coerceAtLeast(0)
        queue(uris, if (lent) uris else uris - kept.toSet())
        return null
    }

    private fun queue(uris: List<Uri>, lent: List<Uri> = emptyList()) {
        val asked = store.choices()
        calls.incrementAndGet()
        synchronized(todo) {
            for (uri in uris) if (todo.none { it.uri == uri }) todo += Errand(uri, asked, if (uri in lent) scope.async { store.open(uri) } else null)
            if (job == null) start() else _state.update { it?.copy(of = it.nth - 1 + todo.size, call = calls.get()) }
        }
        scope.launch { remember() }
    }

    /** One after the other until nothing is left. What is asked for while this comes to its end gets another round. */
    private fun start() {
        _state.value = ModelImport(0f, of = todo.size, call = calls.get())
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
        unread.delete()
        // Those that are here now and whole, by what they are called, and why the others are not. Another file in the same choice may bring what is missing in a damaged one.
        val here = LinkedHashSet<String>()
        val hurt = LinkedHashMap<String, String>()
        val failed = LinkedHashMap<String, String>()
        var mended = 0
        var done = 0
        var last: ModelFile? = null
        var mind: ModelFile? = null
        while (true) {
            val next = synchronized(todo) { todo.firstOrNull() } ?: break
            done++
            var name = "αρχείο $done"
            try {
                // Some have to be fetched from elsewhere before they open, and that may take a while. Whose turn it is shows already.
                if (next.file == null) {
                    store.title(next.uri)?.let {
                        name = it
                        show(it, done, 0f)
                    }
                }
                val chosen = open(next)
                name = Recommended.title(chosen.name, chosen.size)
                // Closed in every case, also when nobody wants it any more before it is read.
                val came = chosen.content.use { bring(chosen, next.asked, name, done) }
                mended += came.mended
                last = came.model
                name = Recommended.title(came.model)
                hurt -= name
                failed -= name
                val wrong = came.condition?.takeIf { it.hurt.isNotEmpty() }
                if (wrong == null) here += name else hurt[name] = "Το αρχείο του $name ${damaged(wrong.hurt.size, wrong.pieces)}"
                // Of several minds only one is opened, when all are here: next to a copy it would only be in the way.
                if (came.model.kind == ModelKind.Chat) mind = came.model.takeIf { it.active } ?: mind else _arrived.emit(came.model)
            } catch (e: CancellationException) {
                mind?.let { _arrived.tryEmit(it) }
                throw e
            } catch (e: Exception) {
                // The other files may still be good.
                failed[name] = e.inWords("Το αρχείο δεν διαβάζεται. Διάλεξέ το ξανά, και αν δεν γίνει, κατέβασέ το πάλι.")
            } finally {
                next.close()
                synchronized(todo) { todo.remove(next) }
                runCatching { context.contentResolver.releasePersistableUriPermission(next.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                remember()
            }
        }
        val lost = gone.also { gone = 0 }
        val wrong = failed + hurt
        val reasons = ArrayList<String>()
        // What did come is not to be forgotten over what did not, and among several everybody has to know which one is meant.
        if (here.isNotEmpty()) reasons += "${if (here.size == 1) "Αντιγράφηκε" else "Αντιγράφηκαν"}: ${here.joinToString(", ")}."
        for ((name, why) in wrong) reasons += if (done == 1 || name in why) why else "${name.replaceFirst("αρχείο ", "Αρχείο ")}: $why"
        if (lost == 1) reasons += "Ένα αρχείο που είχες διαλέξει δεν διαβάζεται πια, γιατί στο μεταξύ έκλεισε η εφαρμογή. Διάλεξέ το ξανά."
        if (lost > 1) reasons += "$lost αρχεία που είχες διαλέξει δεν διαβάζονται πια, γιατί στο μεταξύ έκλεισε η εφαρμογή. Διάλεξέ τα ξανά."
        val bad = wrong.isNotEmpty() || lost > 0
        val brief = if (!bad) "" else if (wrong.size == 1 && lost == 0) "Το ${wrong.keys.single().let { if (done == 1) it.replace("αρχείο 1", "αρχείο") else it }} δεν ήρθε όπως έπρεπε" else "Δεν ήρθαν όλα τα αρχεία όπως έπρεπε"
        end(
            ModelImport(
                1f, if (bad) reasons.joinToString("\n\n") else null, arrived = !bad, mended, mind ?: last, again = failed.isNotEmpty() || lost > 0, round = rounds.incrementAndGet(), call = calls.get(),
                names = here.toList(), brief = brief,
            ),
        )
        mind?.let { _arrived.emit(it) }
    }

    /** This is how it ended. What went wrong stays on the disk until somebody has read it. */
    private fun end(news: ModelImport) {
        if (news.error != null) runCatching { unread.writeText("${news.again}\n${news.brief}\n${news.error}") }
        _state.value = news
    }

    /** How far the file is whose turn it is. */
    private fun show(name: String, nth: Int, fraction: Float) {
        _state.value = ModelImport(fraction, name = name, nth = nth, of = nth - 1 + synchronized(todo) { todo.size }, call = calls.get())
    }

    private suspend fun open(errand: Errand): Chosen = try {
        (errand.file ?: scope.async { store.open(errand.uri) }.also { errand.file = it }).await()
    } catch (e: Exception) {
        // Without its name or its address: it may be anything.
        if (e !is CancellationException) journal.note("Ένα αρχείο δεν ανοίγει: ${e.javaClass.simpleName}")
        throw e
    }

    private suspend fun bring(chosen: Chosen, asked: Map<ModelKind, Int>, name: String, nth: Int): Arrival {
        show(name, nth, 0f)
        val begun = SystemClock.elapsedRealtime()
        val seconds = { "${(SystemClock.elapsedRealtime() - begun) / 1000} s" }
        val given = chosen.name
        journal.note("Αντιγράφω ${if (given.endsWith(".gguf") || given.endsWith(".bin")) given else "αρχείο .${given.substringAfterLast('.', "?")}"}, ${chosen.size} bytes, ελεύθερα ${ModelStore.gigabytes(store.free)}")
        try {
            return store.add(chosen, null, asked) { show(name, nth, it) }.also {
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
     * When nothing was on its way, there may still be something to tell.
     */
    suspend fun takeUp() = withContext(Dispatchers.IO) {
        val left = before.drop(1).filter { it.isNotBlank() }.map(Uri::parse)
        if (left.isEmpty()) {
            val old = runCatching { unread.readLines() }.getOrDefault(emptyList())
            if (old.size > 2) {
                val told = ModelImport(1f, old.drop(2).joinToString("\n"), again = old[0].toBoolean(), round = rounds.incrementAndGet(), brief = old[1])
                _state.update { it ?: told }
            }
            return@withContext
        }
        starts = (before.first().toIntOrNull() ?: 0) + 1
        val readable = if (starts > MOST_STARTS) emptyList() else left.filter { store.readable(it) }
        journal.note("Η αντιγραφή κόπηκε, η εφαρμογή έκλεισε (${guard.lastEnd()}). Συνεχίζω ${readable.size} από ${left.size}")
        // Whatever is being copied now tells about the others at its end.
        gone = (left.size - readable.size - handed.get()).coerceAtLeast(0)
        if (readable.isNotEmpty()) {
            queue(readable)
        } else {
            remember()
            if (_state.value?.copying != true) {
                gone = 0
                end(ModelImport(1f, CUT_SHORT, again = true, round = rounds.incrementAndGet(), brief = "Η αντιγραφή ενός μοντέλου κόπηκε στη μέση"))
            }
        }
    }

    /** Nobody wants any of them any more. */
    fun cancel() {
        gone = 0
        val (left, now) = synchronized(todo) { (todo.toList() to job).also { todo.clear() } }
        now?.cancel()
        // Not before it has stopped reading.
        now?.invokeOnCompletion { for (errand in left) errand.close() }
    }

    /** The person has read how it ended, and does not need it any more. */
    fun dismiss() {
        _state.update { if (it?.copying == false) null else it }
        read()
    }

    /** The person has had the time to read it. It stays where it is written, but no other page and no later start of the app tells it again. */
    fun read() {
        _state.update { if (it?.copying == false) it.copy(brief = "") else it }
        scope.launch { if (_state.value?.copying != true) unread.delete() }
    }

    private companion object {
        const val MOST_STARTS = 3
        const val NOTHING_CAME = "Δεν μου ήρθε κανένα αρχείο. Στη λίστα πάτα μία φορά πάνω στο όνομα του αρχείου. Αν απλώς σημαδευτεί με ✓, πάτα «Επιλογή» στο πάνω μέρος."
        const val NO_OTHER_CAME = "Δεν μου ήρθε άλλο αρχείο. Στη λίστα πάτα μία φορά πάνω στο όνομά του, ή «Επιλογή» στο πάνω μέρος αν έχει σημαδευτεί με ✓."
        const val CUT_SHORT = "Η αντιγραφή κόπηκε στη μέση, γιατί η εφαρμογή έκλεισε. Διάλεξε ξανά το αρχείο, και άφησε ανοιχτή την εφαρμογή ώσπου να τελειώσει."
    }
}

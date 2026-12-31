package com.whisperlm.app

import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.settings.EarNote
import com.whisperlm.app.domain.Heard
import com.whisperlm.app.domain.Trial
import com.whisperlm.app.domain.Trial.End
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.ml.whisper.DeadModelException
import com.whisperlm.app.ml.whisper.NoModelException
import com.whisperlm.app.ml.whisper.Transcript
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.Word
import com.whisperlm.app.processing.Relay
import com.whisperlm.app.processing.Tryout
import com.whisperlm.app.processing.capable
import com.whisperlm.app.ui.screens.dialogue.againWith
import com.whisperlm.app.ui.screens.dialogue.listensNext
import com.whisperlm.app.ui.screens.dialogue.willListen
import com.whisperlm.app.ui.screens.workshop.fetchAgain
import com.whisperlm.app.ui.screens.workshop.trialInWords
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a hearing model is tried, and who listens when the one in use gives nothing. */
class EarsTest {
    private fun ear(name: String, bytes: Long, active: Boolean = false) =
        ModelFile(ModelKind.Speech, object : File("/models/$name") { override fun length() = bytes }, active, sharp = name.endsWith(".gguf"))

    private val large = ear("cohere-transcribe-2.0-Q4_K_M.gguf", 1_404_711_296, active = true)
    private val nano = ear("cohere-transcribe-2.0-nano-Q4_K_M.gguf", 334_728_224)
    private val whisper = ear("ggml-large-v3-turbo-q5_0.bin", 574_041_195)

    // The trial

    @Test fun aTrialCountsTheWordsOfTheRecording() {
        assertEquals(39, Trial.WORDS)
        assertEquals(Trial(39, 39), Trial.of(Trial.TEXT))
        assertEquals("Accents, capitals and commas do not matter", Trial(39, 39), Trial.of(Trial.TEXT.uppercase().replace("ΎΣΤΡΑ", "υστρα").replace(",", " —")))
        assertTrue("In another order they are not what was said", Trial.of(Trial.TEXT.split(' ').reversed().joinToString(" ")).failed(sharp = true))
        assertEquals(Trial(0, 0), Trial.of(""))
        assertEquals(Trial(0, 4), Trial.of("Nobody said anything here"))

        // What the models made of it on a computer, with the engine of this app.
        val wrote = mapOf(
            "Επομένως, το μολύβι όταν εμφανίστηκε έγινε ένας καλός φίλος για πολλούς. Ο κόσμος πλέον γράφει μηνύματα σε οθόνες υπολογιστών χωρίς να χρειάζεται ποτέ να " +
                "πιάσει ξύστρα. Κάποιος μπορεί να αναρωτηθεί τι θα του γίνει το πληκτρολόγιο όταν εμφανιστεί κάτι νεότερο." to Trial(38, 40),
            "Επομένως, το μολύβι όταν εμφανίστηκε έγινε ένας καλός φίλος για πολλούς. Ο κόσμος πλέον γράφει μηνύματα σε οθόνες υπολογιστών χωρίς να χρειάζεται ποτέ να " +
                "πιάσει ξύστρα. Κάποιον μπορεί να νιώθει ότι θα απογίνει το πληκτρολόγιο όταν εμφανιστεί κάτι νεότερο." to Trial(36, 39),
            "Επομένως, το μολύμιο ήταν εφανίστηκε και γίνεται ένας καλός φλούς για πολλούς. Ο κόσμος πλέον γράφει μνήματα σε οθόνες υπολογιστών χωρίς να χρειάζεται ποτέ να " +
                "πιάσει ξύστρα. Κάποιος μπορεί να νόησε τι θα απογίνει το πληστοβόλιο των εφαρματικών του νεότερου." to Trial(27, 40),
            "Επομένος το μολύδο ταρεφαλισκή για να σκέροσεις για πολλούς." to Trial(3, 9),
        )
        for ((text, trial) in wrote) assertEquals(text, trial, Trial.of(text))
        assertEquals("The workshop says what to expect of the two", listOf(Trial.LARGE_WRITES, Trial.NANO_WRITES), wrote.values.take(2).map { it.right })
    }

    @Test fun aTrialShowsWhetherAModelWorksHere() {
        for (sharp in listOf(true, false)) {
            assertFalse(Trial(36, 39).failed(sharp))
            assertTrue("$sharp", End.entries.filter { it != End.Done }.all { Trial(end = it).failed(sharp) })
        }
        // Those that know Greek write nearly everything. One of them that writes next to nothing is broken; a small Whisper may just be weak.
        assertTrue(Trial(12, 30).failed(sharp = true) && Trial(0, 0).failed(sharp = true) && !Trial(13, 30).failed(sharp = true))
        assertFalse(Trial(3, 9).failed(sharp = false))

        assertEquals("Στη δοκιμή έγραψε σωστά 38 από τις 39 λέξεις", trialInWords(Trial(38, 40), sharp = true))
        assertEquals("Στη δοκιμή έγραψε σωστά 3 από τις 39 λέξεις", trialInWords(Trial(3, 9), sharp = false))
        assertTrue(trialInWords(Trial(3, 9), sharp = true).startsWith("Στη δοκιμή έγραψε σωστά 3 από τις 39 λέξεις. Δεν δουλεύει σωστά σε αυτό το κινητό."))
        assertEquals("Each end has words of its own", End.entries.size, End.entries.map { trialInWords(Trial(end = it), sharp = true) }.toSet().size)
        assertEquals("What the phone is not enough for", listOf(End.Fatal, End.Slow), End.entries.filter { Trial(end = it).tooMuch })
        assertTrue("The words say the time that the app allows", "${Tryout.LIMIT_MS / 60_000}" == "5" && "πέντε λεπτά" in trialInWords(Trial(end = End.Slow), sharp = false))
        assertTrue("What the app does about it stands where the reason stands", listOf(End.Fatal, End.Slow).all { "δεν του δίνω συνομιλία πριν περάσει τη δοκιμή («Δοκιμή ξανά»)" in trialInWords(Trial(end = it), sharp = true) })
        // Another copy of the file mends what may be the fault of the file, and nothing else.
        assertEquals("Also where it ran to its end and wrote other words", listOf(End.Done, End.Unreadable, End.Broken), End.entries.filter { fetchAgain(Trial(end = it, light = true), sharp = true) })
        assertEquals("One with a single way has nothing left either", listOf(End.Unreadable, End.Broken), End.entries.filter { fetchAgain(Trial(end = it), sharp = false) })
        assertTrue(!fetchAgain(Trial(38, 40), sharp = true) && !fetchAgain(null, sharp = true))
    }

    /** Whoever is told to fetch a gigabyte once more has to be told so for a reason. */
    @Test fun nobodyIsSentForAnotherFileBeforeEverythingWasTried() {
        for (end in listOf(End.Done, End.Unreadable, End.Broken)) for (trial in listOf(Trial(end = end), Trial.decode("0 0 $end")!!)) {
            assertFalse("$trial", fetchAgain(trial, sharp = true))
            assertTrue("$trial", "Μην το κατεβάσεις ακόμα ξανά: στην επόμενη δοκιμή θα ελέγξω το αρχείο του, και αν χρειαστεί θα ακούσει με δεύτερο τρόπο." in trialInWords(trial, sharp = true))
        }
        assertTrue("A Whisper that an older version failed", trialInWords(Trial.decode("0 0 Broken")!!, sharp = false).endsWith("στην επόμενη δοκιμή θα ελέγξω το αρχείο του."))
        // Written for another program: the same file once more would be no better, whether it is known or not.
        for (foreign in listOf(Trial(end = End.Foreign), Trial(end = End.Foreign, light = true), Trial(end = End.Foreign, pieces = 84))) {
            assertFalse(fetchAgain(foreign, sharp = true) || foreign.mayYetWork(sharp = true))
            assertTrue("Μην το κατεβάσεις ξανά, πάρε ένα από αυτά που προτείνω." in trialInWords(foreign, sharp = true))
        }
        // Everything was tried, and nobody knows how the file should be.
        assertEquals("Σταμάτησε από σφάλμα. Κατέβασε ξανά το αρχείο του, ή διάλεξε άλλο.", trialInWords(Trial(end = End.Broken, light = true), sharp = true))
    }

    /** Nobody is sent to download a gigabyte once more for a file that is right. */
    @Test fun onlyADamagedFileIsFetchedAgain() {
        for (end in End.entries) {
            val right = Trial(end = end, light = true, pieces = 84)
            assertFalse("$end", fetchAgain(right, sharp = true))
            val words = trialInWords(right, sharp = true)
            assertTrue(words, "κατέβασ" !in words.lowercase() || "μην το κατεβάσεις ξανά" in words)
            val hurt = right.copy(hurt = 3)
            assertTrue("$end", fetchAgain(hurt, sharp = true))
            assertTrue(trialInWords(hurt, sharp = true).startsWith("Το αρχείο του χάλασε στη λήψη: 3 από τα 84 κομμάτια του είναι λάθος. Κατέβασέ το ξανά"))
        }
        // One that works all the same says both.
        val works = Trial(38, 40, pieces = 84, hurt = 1)
        assertTrue(fetchAgain(works, sharp = true))
        assertTrue(trialInWords(works, sharp = true).startsWith("Στη δοκιμή έγραψε σωστά 38 από τις 39 λέξεις, αλλά το αρχείο του χάλασε στη λήψη: 1 από τα 84 κομμάτια"))
        assertEquals("Στη δοκιμή έγραψε σωστά 38 από τις 39 λέξεις", trialInWords(Trial(38, 40, pieces = 84), sharp = true))
        assertEquals(
            "Στη δοκιμή έγραψε σωστά 38 από τις 39 λέξεις. Ακούει με τρόπο που θέλει λίγη μνήμη, γιατί ο συνηθισμένος εδώ δεν δούλεψε.",
            trialInWords(Trial(38, 40, light = true, pieces = 84), sharp = true),
        )
        // What was too much in the usual way has another one to go, a model with only one way does not.
        for (end in listOf(End.Fatal, End.Slow)) {
            assertTrue("Στην επόμενη δοκιμή θα ακούσει με τρόπο που θέλει πολύ λιγότερη μνήμη." in trialInWords(Trial(end = end), sharp = true))
            for (last in listOf(trialInWords(Trial(end = end, light = true), sharp = true), trialInWords(Trial(end = end), sharp = false), trialInWords(Trial.decode("0 0 $end")!!, sharp = false))) {
                assertTrue(last, "επόμενη δοκιμή" !in last && "Διάλεξε" in last)
            }
        }
    }

    @Test fun whichWayAModelGoesNext() {
        fun next(trial: Trial, sharp: Boolean = true) = trial.goesLight(sharp) to trial.mayYetWork(sharp)
        assertEquals("It works as it always did", false to false, next(Trial(38, 40)))
        assertEquals("It works in the light way", true to false, next(Trial(38, 40, light = true)))
        assertEquals("Nothing is left to try", false to false, next(Trial(3, 9, light = true)))
        for (end in listOf(End.Unreadable, End.Broken, End.Done)) assertEquals("Only the usual way has failed, in a conversation or because nobody came to the other one", true to true, next(Trial(end = end)))
        assertEquals("Its file is none for this app, whichever way", false, next(Trial(end = End.Foreign)).second)
        for (end in listOf(End.Fatal, End.Slow)) assertEquals("$end", listOf(true to true, true to false), listOf(false, true).map { next(Trial(end = end, light = it)) })
        assertEquals("A version of the app that never looked at the file has failed it", false to true, next(Trial.decode("0 0 Unreadable")!!))
        assertEquals("And let it pass", false to false, next(Trial.decode("38 40 Done")!!))
        assertEquals("A damaged file is as damaged in the other way", false to false, next(Trial(end = End.Broken, pieces = 84, hurt = 3)))
        // Whisper has only one way. What an older version failed is looked at once more, for its file; but one that was too much for the phone would be so again.
        for (end in End.entries.filter { it != End.Done }) {
            assertEquals("$end", listOf(false to false, false to (end == End.Unreadable || end == End.Broken)), listOf(false, null).map { next(Trial(end = end, light = it), sharp = false) })
        }
    }

    @Test fun nobodyIsPromisedAModelThatMayNotListen() {
        val here = listOf(large, nano)
        assertEquals(listOf("Cohere Transcribe 2"), listensNext(here, emptyMap()))
        assertEquals(listOf("Cohere Transcribe 2"), listensNext(here, mapOf(large.name to EarNote(trial = Trial(38, 40)), nano.name to EarNote(trial = Trial(end = End.Fatal)))))
        // It is tried first, or passed over while there is another one: who listens then is not known beforehand.
        for (failed in listOf(Trial(0, 7), Trial(end = End.Broken), Trial(end = End.Fatal), Trial(end = End.Slow))) {
            assertEquals("$failed", emptyList<String>(), listensNext(here, mapOf(large.name to EarNote(trial = failed)), setOf(nano.name)))
        }
        assertEquals("None is in use", emptyList<String>(), listensNext(listOf(nano), emptyMap()))
    }

    @Test fun whoeverListensAlongIsNamedBeforehand() {
        val small = listOf(ear(large.name, large.sizeBytes), whisper, ear(nano.name, nano.sizeBytes, active = true))
        assertEquals(listOf("Cohere Transcribe 2 Nano"), listensNext(small, emptyMap()))
        val all = setOf(large.name, whisper.name)
        val names = listensNext(small, emptyMap(), all)
        assertEquals("The best one first, whichever is in use", listOf("Cohere Transcribe 2", "Cohere Transcribe 2 Nano"), names.take(2))
        assertEquals(3, names.size)
        assertEquals("One that does not work here stays out", 2, listensNext(small, mapOf(large.name to EarNote(trial = Trial(end = End.Broken))), all).size)
        assertEquals("So do those that do not know the language, but for the one in use", listOf(names[1], names[2]), listensNext(small, emptyMap(), all, "sq"))
        assertEquals("The one in use alone is no council", 1, listensNext(small, emptyMap(), setOf(nano.name)).size)

        assertEquals("Με το Α, που είναι τώρα σε χρήση" to "Θα την ακούσει το Α. ", againWith(listOf("Α")) to willListen(listOf("Α")))
        assertEquals("Με το Α, το Β και το Γ, που ακούν μαζί", againWith(listOf("Α", "Β", "Γ")))
        assertEquals("Θα την ακούσουν το Α και το Β, το ένα μετά το άλλο. ", willListen(listOf("Α", "Β")))
        assertEquals("", willListen(emptyList()))
    }

    @Test fun aTrialIsReadAsItWasWritten() {
        for (trial in listOf(Trial(38, 40), Trial(), Trial(1, 2, light = true, pieces = 84, hurt = 3)) + End.entries.flatMap { listOf(Trial(2, 5, it), Trial(2, 5, it, light = null)) }) {
            assertEquals(trial, Trial.decode(trial.encoded()))
        }
        assertEquals("As version 2.4 wrote it", Trial(38, 40, light = null), Trial.decode("38 40 Done"))
        for (nonsense in listOf("", "38", "38 40", "38 40 Sometime", "x 40 Done", "38 40 Done more", "38 40 Done Heavy 84 0", "38 40 Done Light 84", "38 40 Done Light 84 x")) assertNull(nonsense, Trial.decode(nonsense))
    }

    /** The engine reads recordings as the app makes them, and the trial has to be one of those. */
    @Test fun theRecordingOfTheTrialIsInTheApp() {
        val bytes = File("src/main/assets/trial/greek.wav").readBytes()
        val head = ByteBuffer.wrap(bytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF" to "WAVEfmt ", String(bytes, 0, 4) to String(bytes, 8, 8))
        assertEquals("PCM, one channel, sixteen thousand times a second, sixteen bits", listOf(1, 1, 16_000, 16), listOf(head.getShort(20).toInt(), head.getShort(22).toInt(), head.getInt(24), head.getShort(34).toInt()))
        assertEquals("data" to bytes.size - 44, String(bytes, 36, 4) to head.getInt(40))
        assertEquals("About twenty seconds", 20.5, (bytes.size - 44) / 32_000.0, 0.1)
    }

    @Test fun whatFailedOrIsTooLargeIsNotAskedAgain() {
        val all = listOf(large, nano, whisper)
        fun left(vararg trials: Pair<ModelFile, Trial>) = capable(all, trials.associate { (ear, trial) -> ear.name to EarNote(trial = trial) })
        assertEquals(all, left())
        assertEquals(all, left(large to Trial(38, 40), whisper to Trial(3, 9)))
        assertEquals("That one is damaged, the others are not", listOf(nano, whisper), left(large to Trial(end = End.Unreadable)))
        assertEquals(listOf(large, whisper), left(nano to Trial(0, 0)))
        assertEquals("What was too much for the memory says something about the larger ones as well", listOf(nano), left(whisper to Trial(end = End.Fatal)))
        assertTrue(left(nano to Trial(end = End.Fatal)).isEmpty())
        assertEquals("A trial of its own that it passed says more about a model than its size", listOf(large, nano), left(whisper to Trial(end = End.Fatal), large to Trial(38, 40)))
        assertEquals(listOf(large), left(nano to Trial(end = End.Fatal), large to Trial(38, 40)))
        assertEquals("What was too slow says nothing about the others: a larger file may be of a quicker kind", listOf(large, nano), left(whisper to Trial(end = End.Slow)))
        assertEquals("Notes about a file that is gone hold nobody back", all, capable(all, mapOf("gone.gguf" to EarNote(trial = Trial(end = End.Fatal)))))
    }

    @Test fun theBestOneThatKnowsTheLanguageComesFirst() {
        val other = ear("Another-nano.gguf", 334_728_224)
        val all = listOf(whisper, nano, other, large)
        assertEquals(listOf(large, other, nano, whisper), all.sortedWith(ModelStore.bestFirst("el")))
        assertEquals("Of Albanian only Whisper knows anything", listOf(whisper, large, other, nano), all.sortedWith(ModelStore.bestFirst("sq")))
        assertEquals(whisper to large, ModelStore.successor(all, "sq") to ModelStore.successor(all, "el"))
    }

    @Test fun aTextIsOnlyLeftToOneThatWritesItBetter() {
        fun betters(ear: ModelFile, writer: ModelFile, language: String = "el", spoken: String = "el", equal: Boolean = false) = Recommended.betters(ear, writer.name, language, spoken, equal)
        assertEquals(listOf(true, true, true), listOf(betters(large, nano), betters(large, whisper), betters(nano, whisper)))
        assertEquals(listOf(false, false, false), listOf(betters(nano, large), betters(whisper, large), betters(whisper, nano)))
        for (ear in listOf(large, nano, whisper)) assertEquals("${ear.name}: as good as itself, and no better", false to true, betters(ear, ear) to betters(ear, ear, equal = true))
        // Where a language is spoken, or was heard, that only Whisper knows, the others would write nonsense over it.
        assertFalse(betters(large, whisper, spoken = "sq") || betters(large, whisper, language = "sq") || betters(large, large, language = "sq", equal = true))
        assertTrue("There is no text to lose", betters(large, whisper, language = "?"))
    }

    // Who listens

    private val listened = mutableListOf<Pair<String, String?>>()

    /** Who listened in the place of one that was passed over, and of whom. */
    private val inPlace = mutableListOf<Pair<String, String>>()
    private val tried = mutableListOf<String>()
    private val retired = mutableListOf<Pair<String, Trial>>()

    private fun wrote(ear: ModelFile, words: Int = 1, voiceMs: Long = 60_000, silentMs: Long = 0) = Transcript(
        "el", List(words) { TranscriptSegment(it * 1_000L, it * 1_000L + 900, listOf(Word(it * 1_000L, it * 1_000L + 900, " λέξη"))) }, emptyList(), ear.name,
        Heard(120_000, 120_000 - silentMs, voiceMs, silentMs, 4, if (words == 0) 4 else 0, words, -50, -30, clear = false, twice = false),
    )

    /**
     * Lets the models listen one after the other, each as [does] says. Without a word in [trials], nobody can tell
     * whether a model works. As in the app, those that have [written] on this phone are not asked about a trial before
     * they listen, and a Whisper only when there is a note about it. The files of those that are [gone] have just been
     * deleted, those of [goneSince] while they listened. The first one is [alone] when no other model on the phone may
     * work, whoever else is among [ears].
     */
    private suspend fun relay(
        vararg ears: ModelFile, trials: Map<ModelFile, Trial> = emptyMap(), written: Set<ModelFile> = emptySet(), gone: Set<ModelFile> = emptySet(),
        goneSince: Set<ModelFile> = emptySet(), alone: Boolean = ears.size == 1, does: (ModelFile) -> Transcript,
    ): Transcript {
        listOf(listened, inPlace, tried, retired).forEach { it.clear() }
        return Relay(
            listen = { ear, after, instead ->
                listened += ear.name to after?.name
                if (instead != null) inPlace += ear.name to instead.name
                does(ear)
            },
            trial = { ear, before ->
                if (ear in gone || !before && ear in goneSince) throw NoModelException("x")
                if (before && ear in written || !ear.sharp && ear !in trials) null else trials[ear].also { tried += if (before) first(ear) else ear.name }
            },
            retire = { ear, trial -> retired += ear.name to trial },
        ).run(ears.toList(), alone)
    }

    private fun names(vararg ears: ModelFile) = ears.map { it.name }

    /** A trial that was asked for before the model listened. */
    private fun first(ear: ModelFile) = "${ear.name} first"
    private val works = Trial(38, 40)

    @Test fun theFirstWordsWin() = runTest {
        val transcript = relay(large, nano, written = setOf(large)) { wrote(it) }
        assertEquals(wrote(large), transcript)
        assertEquals(listOf(large.name to null), listened)
        assertTrue("One that has written here before, and writes again, is not tried", tried.isEmpty() && retired.isEmpty())
    }

    @Test fun nobodyIsGivenARecordingBeforeATrialHasShownThatItWorks() = runTest {
        // It works: it listens, and nobody else has to.
        assertEquals(large.name, relay(large, nano, trials = mapOf(large to works)) { wrote(it) }.ear)
        assertEquals(listOf(first(large)) to names(large), tried to listened.map { it.first })
        // It does not: that takes half a minute, where it would have listened to all of it in vain, or written other words than were said.
        val transcript = relay(large, nano, trials = mapOf(large to Trial(0, 7), nano to works)) { wrote(it) }
        assertEquals("It never listened, so it did not listen in vain", nano.name to 0, transcript.ear to transcript.heard?.inVain)
        assertEquals("Nor is it said of it that it wrote nothing", listOf(nano.name to null) to listOf(nano.name to large.name), listened to inPlace)
        assertEquals(listOf(large.name to Trial(0, 7)), retired)
        assertEquals(listOf(first(large), first(nano)), tried)
        // There is no other one: that is said at once, and not after an hour.
        val complaint = runCatching { relay(large, trials = mapOf(large to Trial(0, 7))) { wrote(it) } }.exceptionOrNull()
        assertTrue(complaint.toString(), complaint is Complaint && "Το Cohere Transcribe 2 δεν πέρασε τη δοκιμή σε αυτό το κινητό" in complaint.message!!)
        assertTrue(listened.isEmpty())
        assertEquals(listOf(large.name to Trial(0, 7)), retired)
        // One that has brought the app down is not asked when another can listen. Alone it is: whoever counts the deaths puts an end to that.
        relay(large, nano, trials = mapOf(large to Trial(end = End.Fatal))) { wrote(it) }
        assertEquals(names(nano) to listOf(large.name to Trial(end = End.Fatal)), listened.map { it.first } to retired)
        assertEquals(large.name, relay(large, trials = mapOf(large to Trial(end = End.Fatal))) { wrote(it) }.ear)
        assertTrue(retired.isEmpty())
        // The same goes for one that was stopped because its trial took minutes: slow words are better than none.
        relay(large, nano, trials = mapOf(large to Trial(end = End.Slow))) { wrote(it) }
        assertEquals(names(nano) to listOf(large.name to Trial(end = End.Slow)), listened.map { it.first } to retired)
        assertEquals(large.name, relay(large, trials = mapOf(large to Trial(end = End.Slow))) { wrote(it) }.ear)
        assertTrue(retired.isEmpty())
        // Another one may be on the phone without being among those that listen: it would not better the text that is there.
        for (tooMuch in listOf(End.Fatal, End.Slow)) {
            val refused = runCatching { relay(large, trials = mapOf(large to Trial(end = tooMuch)), alone = false) { wrote(it) } }.exceptionOrNull()
            assertTrue(refused.toString(), refused is Complaint && "δεν πέρασε τη δοκιμή σε αυτό το κινητό" in refused.message!!)
            assertEquals(emptyList<String>() to listOf(large.name to Trial(end = tooMuch)), listened.map { it.first } to retired)
        }
        // The words of a trial say too little about a small Whisper, but how the trial ended counts for it as for the others.
        assertEquals(whisper.name, relay(whisper, nano, trials = mapOf(whisper to Trial(0, 0))) { wrote(it) }.ear)
        assertEquals(listOf(first(whisper)) to 0, tried to retired.size)
        relay(whisper, nano, trials = mapOf(whisper to Trial(end = End.Fatal))) { wrote(it) }
        assertEquals(names(nano) to listOf(whisper.name to Trial(end = End.Fatal)), listened.map { it.first } to retired)
        assertEquals(whisper.name, relay(whisper, nano) { wrote(it) }.ear)
        assertTrue("Nobody asks one of which nothing is noted", tried.isEmpty())
    }

    @Test fun whenOneWritesNothingTheNextOneListens() = runTest {
        val transcript = relay(large, nano, whisper, trials = mapOf(large to works, nano to works)) { wrote(it, words = if (it == nano) 7 else 0) }
        assertEquals(nano.name to 7, transcript.ear to transcript.segments.size)
        assertEquals("That the better one listened in vain stays with the text", Recommended.LARGE, transcript.heard?.inVain)
        assertEquals(listOf(large.name to null, nano.name to large.name), listened)
        assertEquals("The first one is asked again when it has given nothing", listOf(first(large), large.name, first(nano)) to 0, tried to retired.size)
        // Nobody can tell whether it works: its silence counts.
        assertEquals(Recommended.LARGE, relay(large, nano) { wrote(it, words = if (it == nano) 7 else 0) }.heard?.inVain)
    }

    @Test fun oneThatFailsItsTrialAsWellDoesNotWorkHere() = runTest {
        // It has written here before, so it listens. Now it gives nothing, and the trial shows why.
        val transcript = relay(large, nano, trials = mapOf(large to Trial(0, 0)), written = setOf(large)) { wrote(it, words = if (it == nano) 7 else 0) }
        assertEquals(nano.name to 0, transcript.ear to transcript.heard?.inVain)
        assertEquals("It did listen, and wrote nothing", listOf(large.name to null, nano.name to large.name) to 0, listened to inPlace.size)
        assertEquals(listOf(large.name to Trial(0, 0)), retired)
        // There is no other one. Then this is what went wrong, and not that nobody spoke.
        val complaint = runCatching { relay(large, trials = mapOf(large to Trial(0, 0)), written = setOf(large)) { wrote(it, words = 0) } }.exceptionOrNull()
        assertTrue(complaint.toString(), complaint is Complaint && "Το Cohere Transcribe 2 δεν πέρασε τη δοκιμή σε αυτό το κινητό" in complaint.message!!)
        assertEquals(1 to 1, listened.size to retired.size)
    }

    @Test fun nobodyLooksForWordsWhereNobodySpeaks() = runTest {
        // Hardly a voice: the model is tried, because that may be its fault too, but no other one has to listen to all of it.
        val quiet = relay(large, nano, trials = mapOf(large to works), written = setOf(large)) { wrote(it, words = 0, voiceMs = 2_000) }
        assertEquals(large.name to 0, quiet.ear to quiet.segments.size)
        assertEquals(names(large) to names(large), listened.map { it.first } to tried)
        // One that does not work has no say in that.
        relay(large, nano, trials = mapOf(large to Trial(0, 0)), written = setOf(large)) { wrote(it, words = if (it == nano) 1 else 0, voiceMs = 2_000) }
        assertEquals(names(large, nano), listened.map { it.first })
        // A microphone that was shut off, or an engine that says nothing about the sound: there is nothing to find out.
        relay(large, nano, written = setOf(large)) { wrote(it, words = 0, voiceMs = 0, silentMs = 120_000) }
        assertEquals(names(large) to 0, listened.map { it.first } to tried.size)
        relay(large, nano, written = setOf(large)) { wrote(it, words = 0).copy(heard = null) }
        assertEquals(names(large) to 0, listened.map { it.first } to tried.size)
    }

    @Test fun whenNobodyFindsWordsTheFirstOneIsBelieved() = runTest {
        val nothing = relay(large, nano, whisper, trials = mapOf(large to works, nano to works)) { wrote(it, words = 0) }
        assertEquals(wrote(large, words = 0), nothing)
        assertEquals(names(large, nano, whisper), listened.map { it.first })
        assertEquals("A small Whisper may know too little Greek for a trial to say anything", listOf(first(large), large.name, first(nano), nano.name), tried)
        // The second one is dead. That takes nothing away from what the first one found.
        assertEquals(large.name, relay(large, nano, trials = mapOf(large to works)) { if (it == nano) throw DeadModelException("x", End.Unreadable) else wrote(it, words = 0) }.ear)
        assertEquals(listOf(nano.name to Trial(end = End.Unreadable)), retired)
    }

    @Test fun aDeadModelIsReplacedAtOnce() = runTest {
        for (end in listOf(End.Unreadable, End.Broken, End.Foreign)) {
            val transcript = relay(large, nano, written = setOf(large, nano)) { if (it == large) throw DeadModelException("x", end) else wrote(it) }
            assertEquals(nano.name to 0, transcript.ear to transcript.heard?.inVain)
            assertEquals(listOf(large.name to Trial(end = end)), retired)
            assertEquals("It was asked, and gave nothing", listOf(large.name to null, nano.name to large.name) to 0, listened to inPlace.size)
            assertTrue("There is nothing left to try", tried.isEmpty())
        }
        // Something else went wrong. Only a trial tells whether the model is to blame.
        relay(large, nano, trials = mapOf(large to works), written = setOf(large, nano)) { if (it == large) throw Complaint("Κάτι") else wrote(it) }
        assertEquals(names(large) to 0, tried to retired.size)
        relay(large, nano, trials = mapOf(large to Trial(end = End.Broken)), written = setOf(large, nano)) { if (it == large) throw Complaint("Κάτι") else wrote(it) }
        assertEquals(names(large, nano) to listOf(large.name to Trial(end = End.Broken)), listened.map { it.first } to retired)
        // All of them fail: what went wrong first is said.
        val failure = runCatching { relay(large, nano, trials = mapOf(large to works, nano to works)) { throw Complaint("Κάτι με το ${it.name}") } }.exceptionOrNull()
        assertEquals("Κάτι με το ${large.name}", failure?.message)
    }

    @Test fun whoeverHasGoneOrGivenUpIsNotReplaced() = runTest {
        // Somebody has just deleted the model in use: the recording waits for whatever comes. A stand-in that is gone is passed over.
        assertTrue(runCatching { relay(large, nano) { throw NoModelException("x") } }.exceptionOrNull() is NoModelException)
        assertEquals(1, listened.size)
        val transcript = relay(large, nano, whisper, trials = mapOf(large to works)) { if (it == nano) throw NoModelException("x") else wrote(it, words = if (it == whisper) 2 else 0) }
        assertEquals(whisper.name, transcript.ear)
        assertTrue(runCatching { relay(large, nano) { throw CancellationException("x") } }.exceptionOrNull() is CancellationException)
        assertEquals(1 to 0, listened.size to retired.size)
        // The file may be gone before anybody asks about its trial. The same holds then.
        assertTrue(runCatching { relay(large, nano, gone = setOf(large)) { wrote(it) } }.exceptionOrNull() is NoModelException)
        assertTrue(listened.isEmpty() && retired.isEmpty())
        assertEquals(whisper.name, relay(large, nano, whisper, written = setOf(large), gone = setOf(nano)) { wrote(it, words = if (it == whisper) 2 else 0) }.ear)
        assertEquals(names(large, whisper) to 0, listened.map { it.first } to retired.size)
        assertTrue(runCatching { relay { wrote(it) } }.exceptionOrNull() is NoModelException)

        // Or it goes while it is asked what its silence was worth. That of a stand-in sends nobody back to the start:
        // the others go on, and what the first one found stands.
        val kept = relay(large, nano, whisper, trials = mapOf(large to works), written = setOf(large, nano), goneSince = setOf(nano)) { wrote(it, words = 0) }
        assertEquals(large.name to names(large, nano, whisper), kept.ear to listened.map { it.first })
        assertEquals("Nobody knows what the silence of a file was worth that is not there any more", listOf(large.name, large.name), listened.drop(1).map { it.second })
        relay(large, nano, trials = mapOf(large to works), written = setOf(large, nano), goneSince = setOf(nano)) { if (it == nano) throw Complaint("Κάτι") else wrote(it, words = 0) }
        assertEquals(names(large, nano) to 0, listened.map { it.first } to retired.size)
        // That of the model in use lets the recording wait for whatever comes, as before.
        assertTrue(runCatching { relay(large, nano, goneSince = setOf(large)) { wrote(it, words = 0) } }.exceptionOrNull() is NoModelException)
        assertTrue(runCatching { relay(large, nano, goneSince = setOf(large)) { throw Complaint("Κάτι") } }.exceptionOrNull() is NoModelException)
        assertEquals(1, listened.size)
    }
}

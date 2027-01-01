package com.whisperlm.app

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.Wakefulness
import com.whisperlm.app.core.database.MnemeDatabase
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.data.ChatRepository
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.data.PeopleRepository
import com.whisperlm.app.data.ProcessedDialogue
import com.whisperlm.app.data.ProcessedLine
import com.whisperlm.app.data.ProcessedVoice
import com.whisperlm.app.domain.ChatMessage
import com.whisperlm.app.domain.ChatRole
import com.whisperlm.app.memory.Council
import com.whisperlm.app.memory.Mnemosyne
import com.whisperlm.app.ml.llm.LlmEvent
import com.whisperlm.app.ml.llm.LlmMessage
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.llm.LlmStats
import com.whisperlm.app.ml.llm.LoadedModel
import com.whisperlm.app.ml.llm.Mind
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The whole way from a question to its answer. Only the language model is played by somebody else. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class MnemosyneTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val files = AppFiles(context)
    private val settings = AppSettings(context)
    private val store = ModelStore(context, files, settings, EarNotes(context))
    private val database = Room.inMemoryDatabaseBuilder(context, MnemeDatabase::class.java).allowMainThreadQueries().build()
    private val dialogues = DialogueRepository(database, files)
    private val chat = ChatRepository(database)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mind = Actor()
    private val mnemosyne = Mnemosyne(scope, dialogues, PeopleRepository(database, files), chat, store, mind, Wakefulness(context))

    /** Says what the test tells it to, in small pieces, and remembers what it was asked. It also plays those that think along. */
    private class Actor : Mind {
        val asked = CopyOnWriteArrayList<List<LlmMessage>>()
        var says: (String) -> String = { "" }

        /** What the others say, by the name of their file. One that is not here does not wake up. */
        var others = mapOf<String, (String) -> String>()
        var lost: String? = null

        /** Who was woken up, and who has spoken. */
        val woken = CopyOnWriteArrayList<String>()
        val spoke = CopyOnWriteArrayList<String>()

        override val state = MutableStateFlow<LlmState>(LlmState.Ready(LoadedModel(File("mind.gguf"), "Νους", "", 4096, false, "", 4, null)))
        override suspend fun hopeless() = lost
        override suspend fun wakeUp(urgent: Boolean, who: File?): Boolean {
            woken += who?.name ?: "the one in use"
            return who == null || who.name in others
        }
        override suspend fun warmUp(messages: List<LlmMessage>) = Unit

        /** False while another one is being put in its place: then nobody can say how much room a text takes. */
        var counts = true
        override suspend fun countTokens(text: String) = if (counts) text.length / 3 else -1
        override suspend fun countTokens(messages: List<LlmMessage>) = if (counts) messages.sumOf { it.content.length / 3 } else -1
        override fun stop() = Unit
        override fun generate(messages: List<LlmMessage>, maxTokens: Int, temperature: Float, who: File?) = flow {
            asked += messages
            spoke += who?.name ?: "the one in use"
            emit(LlmEvent.Reading(1, 2))
            val all = (if (who == null) says else others.getValue(who.name))(messages.last().content)
            val said = all.take(maxTokens * 3)
            for (piece in said.chunked(3)) emit(LlmEvent.Text(piece))
            emit(LlmEvent.Finished(LlmStats(if (said == all) LlmStats.DONE else LlmStats.LENGTH, 0, 0, 0, 1, 1)))
        }
    }

    @Before fun aModelIsThere() = runBlocking { bring("mind.gguf") }

    private suspend fun bring(name: String) {
        val file = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN).put("GGUF".toByteArray()).putInt(3).putLong(100).putLong(1)
        file.putLong(20).put("general.architecture".toByteArray()).putInt(8).putLong(6).put("gemma3".toByteArray())
        store.add(Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(file.array()) }), null) {}
    }

    /** Two more minds, which think along with «mind.gguf». */
    private suspend fun company() {
        bring("first.gguf")
        bring("second.gguf")
        store.activate(ModelKind.Chat, "mind.gguf")
        store.thinkAlong("first.gguf", true)
        store.thinkAlong("second.gguf", true)
    }

    @After fun stop() {
        scope.cancel()
        database.close()
    }

    private suspend fun talk(title: String, daysAgo: Int, said: List<String>): Long {
        val id = dialogues.create(File("$title.wav"), title, System.currentTimeMillis() - daysAgo * 86_400_000L, said.size * 10_000L, ByteArray(4))
        val lines = said.mapIndexed { i, text -> ProcessedLine(0, i * 10_000L, i * 10_000L + 9_000, text, emptyList()) }
        assertTrue(dialogues.saveResult(id, ProcessedDialogue("el", lines, listOf(ProcessedVoice(0, null, 5_000, null)), "x-nano.gguf")))
        return id
    }

    private suspend fun answer(ask: () -> Unit): ChatMessage {
        mind.asked.clear()
        ask()
        withTimeout(20_000) { mnemosyne.thinking.first { it == null } }
        assertEquals(null, mnemosyne.error.value)
        return chat.messages.first().last().also { assertEquals(ChatRole.Assistant, it.role) }
    }

    private suspend fun ask(question: String) = answer { mnemosyne.ask(question) }
    private fun ChatMessage.from() = sources.map { it.dialogueId }.distinct()
    private fun read(n: Int) = mind.asked[n].last().content

    @Test fun aConversationThatWasStoredAfterTheLastQuestionIsKnown() = runBlocking {
        talk("Πρωινή συνομιλία, Τρίτη, 10:15", 2, listOf("Ο πελάτης θέλει την προσφορά γραμμένη."))
        mind.says = { "Μια σύνοψη." }
        ask("Κάνε μου σύνοψη της τελευταίας συνομιλίας")
        assertTrue(read(0), "προσφορά" in read(0))

        val title = "Απογευματινή συνομιλία, Πέμπτη, 18:38"
        val id = talk(title, 0, listOf("Η Μαρία θα έρθει κατά τις εννιά.", "Τη βασιλόπιτα θα τη φέρει ο Γιάννης."))
        for (question in listOf("Κάνε μου μια σύντομη σύνοψη της συνομιλίας «$title».", "Κάνε μου σύνοψη της τελευταίας συνομιλίας")) {
            val answer = ask(question)
            assertEquals("Μια σύνοψη." to listOf(id), answer.text to answer.from())
            assertTrue(read(0), "βασιλόπιτα" in read(0) && "προσφορά" !in read(0) && "κατά τις 9" in read(0))
        }
        assertEquals(listOf(id), answer { mnemosyne.askAbout(id, "Σύνοψη") }.from())
    }

    @Test fun whatTheSearchDoesNotBringIsReadInTheLatestConversations() = runBlocking {
        talk("Συνεργείο", 3, listOf("Το αμάξι θέλει τακάκια."))
        val dinner = talk("Τραπέζι", 0, listOf("Το κρέας μπήκε στον φούρνο."))
        val shown = CopyOnWriteArrayList<String>()
        val watcher = scope.launch { mnemosyne.thinking.collect { now -> now?.let { shown += it.text } } }
        mind.says = { if ("κρέας" in it) "Θα φάμε κρέας." else "Δεν αναφέρεται κάτι για αυτό." }
        val answer = ask("Τι θέλει το αμάξι για να φάμε;")
        assertEquals("Θα φάμε κρέας.", answer.text)
        assertEquals(listOf(dinner), answer.from())
        assertEquals(2, mind.asked.size)
        assertTrue("τακάκια" in read(0) && "τακάκια" !in read(1))
        assertTrue("nobody sees that it did not know at first: $shown", shown.none { "αναφέρεται" in it })
        watcher.cancel()
    }

    @Test fun whatNobodySaidIsNotRemembered() = runBlocking {
        talk("Συνεργείο", 0, listOf("Το αμάξι θέλει τακάκια."))
        mind.says = { "Δεν το θυμάμαι από τις συνομιλίες μας." }
        val answer = ask("Πώς λένε τον σκύλο της Ελένης;")
        assertEquals("Δεν το θυμάμαι από τις συνομιλίες μας.", answer.text)
        assertTrue("there is nothing to show for it", answer.sources.isEmpty())
        // What everybody knows is asked of somebody who is nobody's memory.
        mind.says = { if ("τακάκια" in it) "Δεν το θυμάμαι." else "Η Ρώμη." }
        assertEquals("Η Ρώμη.", ask("Ποια είναι η πρωτεύουσα της Ιταλίας;").text)
        assertTrue("τακάκια" !in read(mind.asked.lastIndex))
        assertEquals("a recipe is not looked for", 1, ask("Πώς φτιάχνω μακαρόνια;").let { mind.asked.size })
    }

    @Test fun aLongConversationIsToldPartByPart() = runBlocking {
        val id = talk("Συνέλευση", 0, List(300) { "Αυτό είναι το θέμα με αριθμό $it, και το συζητάμε πολλή ώρα για να βγει μια απόφαση." })
        mind.says = { "- Το θέμα ${Regex("αριθμό (\\d+)").find(it)!!.groupValues[1]}.\n- Και κάτι που δεν τελειώνει " + "ποτέ ".repeat(200) }
        val answer = ask("Κάνε μου σύνοψη της τελευταίας συνομιλίας")
        assertTrue("${mind.asked.size}", mind.asked.size in 3..12)
        assertEquals("every part has its time, and its last point ends", mind.asked.size, Regex("\\*\\*\\d+:\\d\\d – \\d+:\\d\\d\\*\\*\n- Το θέμα \\d+\\.").findAll(answer.text).count())
        assertTrue(answer.text, answer.text.startsWith("**0:00 – ") && "- Το θέμα 0." in answer.text && "ποτέ" !in answer.text)
        assertTrue("to the end", "αριθμό 299" in read(mind.asked.lastIndex))
        assertEquals(listOf(id), answer.from())
    }

    @Test fun whenNobodyCountsNotEverythingIsRead() = runBlocking {
        talk("Συνέλευση", 0, List(300) { "Αυτό είναι το θέμα με αριθμό $it, και το συζητάμε πολλή ώρα για να βγει μια απόφαση." })
        mind.says = { "Ναι." }
        ask("Τι είπαμε για το θέμα με αριθμό 7;")
        val usual = read(0).length
        mind.counts = false
        ask("Τι είπαμε για το θέμα με αριθμό 7;")
        assertTrue("$usual, ${read(0).length}", read(0).length in 300..2 * usual)
    }

    @Test fun aShortQuestionBringsTheOneBeforeItAlong() = runBlocking {
        talk("Ταξίδι", 4, listOf("Το ξενοδοχείο κάνει ογδόντα πέντε ευρώ.", "Είναι στο Μέτσοβο."))
        talk("Συνεργείο", 0, listOf("Το αμάξι θέλει τακάκια."))
        mind.says = { "85 ευρώ." }
        ask("Πόσο κάνει το ξενοδοχείο;")
        mind.says = { "Στο Μέτσοβο." }
        ask("Και πού;")
        assertTrue(read(0), "Πριν ρώτησα: «Πόσο κάνει το ξενοδοχείο;»\nΕρώτηση: Και πού;\n" in read(0) && "Μέτσοβο" in read(0) && "85 ευρώ" in read(0))
        assertFalse("τακάκια" in read(0))
    }

    @Test fun severalAnswerForThemselvesAndTheOneInUseHasTheLastWord() = runBlocking {
        company()
        val id = talk("Ταξίδι", 0, listOf("Το ξενοδοχείο κάνει ογδόντα πέντε ευρώ.", "Είναι στο Μέτσοβο."))
        mind.others = mapOf("first.gguf" to { _ -> "Κάνει 58 ευρώ." }, "second.gguf" to { _ -> "Κάνει 85 ευρώ." })
        mind.says = { text -> if ("αριθμό της" in text) "Απάντηση 1" else "Κάνει 85 ευρώ, στο Μέτσοβο." }
        assertEquals(null, mnemosyne.council.value)
        val shown = CopyOnWriteArrayList<List<String>>()
        val watcher = scope.launch { mnemosyne.thinking.collect { now -> now?.let { shown += listOf(it.mind.orEmpty(), "${it.turn}/${it.minds}", it.drafts.joinToString { d -> "${d.mind}: ${d.text}" }, it.text) } } }
        for (question in listOf("Πόσο κάνει το ξενοδοχείο;", "Κάνε μου σύνοψη της τελευταίας συνομιλίας", "Τι είπαμε σήμερα;")) {
            mind.spoke.clear()
            val answer = ask(question)
            assertEquals("Κάνει 85 ευρώ, στο Μέτσοβο." to listOf(id), answer.text to answer.from())
            assertEquals(listOf("first.gguf", "second.gguf", "the one in use", "the one in use"), mind.spoke)
            assertEquals(Council(listOf("first", "second", "mind"), listOf("mind")), mnemosyne.council.value)
            for (i in 0..2) assertTrue("all read what was said", "Μέτσοβο" in read(i) && question in read(i))
            assertTrue("none of them knows what the other says", (0..2).none { "58 ευρώ" in read(it) })
            // Only after an answer of its own the last one is shown those of the others, below the same words.
            assertEquals(mind.asked[2].dropLast(1), mind.asked[3].dropLast(1))
            val name = if ("σύνοψη" in question) "Σύνοψη" else "Απάντηση"
            assertTrue(read(3), "\n$name 1: Κάνει 85 ευρώ, στο Μέτσοβο.\n$name 2: Κάνει 58 ευρώ.\n$name 3: Κάνει 85 ευρώ.\nΔιάβασε ξανά τ" in read(3))
            assertTrue(read(3).commonPrefixWith(read(2)).substringBeforeLast('\n').trim().endsWith(if ("σύνοψη" in question) "Είναι στο Μέτσοβο." else "Ερώτηση: $question"))
        }
        assertEquals("the same ones are awake in the same order", listOf("first.gguf", "second.gguf", "the one in use"), mind.woken.take(3))
        // While they think, one sees who it is, and what each of them has said.
        assertTrue("$shown", shown.any { it[0] == "second" && it[1] == "2/3" && it[2].startsWith("first: Κάνει 58 ευρώ.") })
        assertTrue("$shown", shown.any { it[0] == "mind" && it[1] == "3/3" && it[2] == "first: Κάνει 58 ευρώ., second: Κάνει 85 ευρώ., mind: Κάνει 85 ευρώ, στο Μέτσοβο." })
        assertTrue("nobody takes the word of one of them for the answer", shown.none { "58" in it[3] })
        watcher.cancel()

        // Nobody has to wait for three of them because of a greeting or a recipe.
        for (question in listOf("Γεια σου!", "Πώς φτιάχνω μακαρόνια;")) {
            mind.spoke.clear()
            ask(question)
            assertEquals(question, listOf("the one in use"), mind.spoke.distinct())
            // Whoever has chosen three is told that it was only one.
            assertEquals(Council(listOf("mind"), listOf("mind")), mnemosyne.council.value)
        }

        // Nobody has to be told that who has chosen one.
        for (name in listOf("first.gguf", "second.gguf")) store.thinkAlong(name, false)
        ask("Πόσο κάνει το ξενοδοχείο;")
        assertEquals(null, mnemosyne.council.value)
    }

    @Test fun aLongConversationIsReadPartByPartByAllOfThem() = runBlocking {
        company()
        val id = talk("Συνέλευση", 0, List(300) { "Αυτό είναι το θέμα με αριθμό $it, και το συζητάμε πολλή ώρα για να βγει μια απόφαση." })
        val first = { text: String -> Regex("αριθμό (\\d+)").find(text)!!.groupValues[1] }
        mind.others = mapOf("first.gguf" to { text -> "- Του πρώτου για το ${first(text)}." }, "second.gguf" to { text -> "- Του δεύτερου για το ${first(text)}." })
        mind.says = { text -> if ("αριθμό της" in text) "«Σύνοψη 3»" else "- Το θέμα ${first(text)}." }
        val answer = ask("Κάνε μου σύνοψη της τελευταίας συνομιλίας")
        val parts = mind.spoke.size / 4
        assertTrue("$parts", parts in 3..6)
        assertEquals(List(parts) { "first.gguf" } + List(parts) { "second.gguf" } + List(2 * parts) { "the one in use" }, mind.spoke)
        for (i in 0 until parts) {
            val number = first(read(i))
            val last = 2 * parts + 2 * i
            assertTrue("It reads the same part as the others, and chooses right after that", "αριθμό $number," in read(last) && "Σύνοψη 1: - Το θέμα $number.\nΣύνοψη 2: - Του πρώτου για το $number.\nΣύνοψη 3: - Του δεύτερου για το $number.\n" in read(last + 1))
        }
        assertEquals(answer.text, parts, Regex("\\*\\*\\d+:\\d\\d – \\d+:\\d\\d\\*\\*\n- Του δεύτερου για το \\d+\\.").findAll(answer.text).count())
        assertEquals(listOf(id), answer.from())
        assertEquals(Council(listOf("first", "second", "mind"), listOf("second")), mnemosyne.council.value)

        // Whoever does not choose keeps to its own, for every part.
        mind.says = { text -> if ("αριθμό της" in text) "" else "- Το θέμα ${first(text)}." }
        val own = ask("Κάνε μου σύνοψη της τελευταίας συνομιλίας").text
        assertEquals(own, parts, Regex("\\*\\*\\d+:\\d\\d – \\d+:\\d\\d\\*\\*\n- Το θέμα \\d+\\.").findAll(own).count())
        mind.says = { "" }
        assertTrue(ask("Κάνε μου σύνοψη της τελευταίας συνομιλίας").text.startsWith("**0:00 – "))
    }

    @Test fun whoeverDoesNotWakeUpOrKnowsNothingIsLeftOut() = runBlocking {
        company()
        talk("Ταξίδι", 0, listOf("Το ξενοδοχείο κάνει ογδόντα πέντε ευρώ."))
        mind.others = mapOf("second.gguf" to { _ -> "Δεν το θυμάμαι από τις συνομιλίες μας." })
        mind.says = { "Κάνει 85 ευρώ." }
        mnemosyne.ask("Πόσο κάνει το ξενοδοχείο;")
        withTimeout(20_000) { mnemosyne.thinking.first { it == null } }
        assertEquals("Κάνει 85 ευρώ.", chat.messages.first().last().text)
        assertEquals("Το «first» δεν μπόρεσε να απαντήσει σε αυτό το κινητό. Η απάντηση βγήκε χωρίς αυτό.", mnemosyne.error.value)
        assertEquals("nothing to compare with", listOf("second.gguf", "the one in use"), mind.spoke)
        assertEquals("one that found nothing has thought about it, too", Council(listOf("second", "mind"), listOf("mind")), mnemosyne.council.value)

        // One that has brought the app down again and again is not asked any more, and the reader is told.
        mind.lost = "first.gguf"
        mind.woken.clear()
        mnemosyne.ask("Πόσο κάνει το ξενοδοχείο;")
        withTimeout(20_000) { mnemosyne.thinking.first { it == null } }
        assertEquals(listOf("second.gguf", "the one in use"), mind.woken)
        assertTrue(mnemosyne.error.value.orEmpty(), "δεν σκέφτεται πια μαζί" in mnemosyne.error.value.orEmpty())
        assertEquals(setOf("second.gguf"), settings.current().minds)
    }

    @Test fun theSameOnesGoOnThinkingTogetherWhenAnotherComesIntoUse() = runBlocking {
        company()
        assertEquals(listOf("first.gguf", "second.gguf", "mind.gguf"), store.minds().map { it.name })
        store.activate(ModelKind.Chat, "first.gguf")
        assertEquals(listOf("mind.gguf", "second.gguf", "first.gguf"), store.minds().map { it.name })
        // A model that is deleted is not missed by anybody, also when it was the one in use.
        store.delete(store.minds().last())
        assertTrue("first.gguf" !in settings.current().minds)
        assertEquals(setOf("mind.gguf", "second.gguf"), store.minds().map { it.name }.toSet())
    }

    @Test fun whatTheOthersHaveSaidIsKeptWhenTheLastOneHasNothingToSay() = runBlocking {
        company()
        val id = talk("Ταξίδι", 0, listOf("Το ξενοδοχείο κάνει ογδόντα πέντε ευρώ."))
        mind.others = mapOf("first.gguf" to { _ -> "Κάνει 58 ευρώ." }, "second.gguf" to { _ -> "Κάνει 85 ευρώ." })
        mind.says = { "" }
        val answer = ask("Κάνε μου σύνοψη της τελευταίας συνομιλίας")
        assertEquals("Κάνει 85 ευρώ." to listOf(id), answer.text to answer.from())
        assertEquals(listOf("second"), mnemosyne.council.value?.wrote)

        // A choice that is none leaves it at its own answer.
        for (choice in listOf("Καμία.", "7", "", "Απάντηση 9", "85 ευρώ.", "2 ή 3")) {
            mind.says = { text -> if ("αριθμό της" in text) choice else "85 ευρώ." }
            val own = ask("Πόσο κάνει το ξενοδοχείο;")
            assertEquals("85 ευρώ." to listOf(id), own.text to own.from())
        }
        // One that does not know it is helped by the others, or finds that they do not know it either.
        mind.says = { text -> if ("αριθμό της" in text) "3" else "Δεν το θυμάμαι από τις συνομιλίες μας." }
        assertEquals("Κάνει 85 ευρώ.", ask("Πόσο κάνει το ξενοδοχείο;").text)
        assertEquals(listOf("second"), mnemosyne.council.value?.wrote)
        assertTrue(read(3), "\nΑπάντηση 1: Δεν το θυμάμαι από τις συνομιλίες μας.\n" in read(3))
        mind.says = { text -> if ("αριθμό της" in text) "1" else "Δεν το θυμάμαι από τις συνομιλίες μας." }
        assertEquals("Δεν το θυμάμαι από τις συνομιλίες μας.", ask("Πόσο κάνει το ξενοδοχείο;").text)
    }
}

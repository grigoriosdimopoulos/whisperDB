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
import com.whisperlm.app.memory.Mnemosyne
import com.whisperlm.app.ml.llm.LlmEvent
import com.whisperlm.app.ml.llm.LlmMessage
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.llm.LlmStats
import com.whisperlm.app.ml.llm.LoadedModel
import com.whisperlm.app.ml.llm.Mind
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
    private val store = ModelStore(context, files, AppSettings(context), EarNotes(context))
    private val database = Room.inMemoryDatabaseBuilder(context, MnemeDatabase::class.java).allowMainThreadQueries().build()
    private val dialogues = DialogueRepository(database, files)
    private val chat = ChatRepository(database)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mind = Actor()
    private val mnemosyne = Mnemosyne(scope, dialogues, PeopleRepository(database, files), chat, store, mind, Wakefulness(context))

    /** Says what the test tells it to, in small pieces, and remembers what it was asked. */
    private class Actor : Mind {
        val asked = CopyOnWriteArrayList<List<LlmMessage>>()
        var says: (String) -> String = { "" }

        override val state = MutableStateFlow<LlmState>(LlmState.Ready(LoadedModel(File("mind.gguf"), "Νους", "", 4096, false, "", 4, null)))
        override suspend fun wakeUp(urgent: Boolean) = true
        override suspend fun warmUp(messages: List<LlmMessage>) = Unit
        override suspend fun countTokens(text: String) = text.length / 3
        override suspend fun countTokens(messages: List<LlmMessage>) = messages.sumOf { it.content.length / 3 }
        override fun stop() = Unit
        override fun generate(messages: List<LlmMessage>, maxTokens: Int, temperature: Float) = flow {
            asked += messages
            emit(LlmEvent.Reading(1, 2))
            val all = says(messages.last().content)
            val said = all.take(maxTokens * 3)
            for (piece in said.chunked(3)) emit(LlmEvent.Text(piece))
            emit(LlmEvent.Finished(LlmStats(if (said == all) LlmStats.DONE else LlmStats.LENGTH, 0, 0, 0, 1, 1)))
        }
    }

    @Before fun aModelIsThere() = runBlocking {
        val file = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN).put("GGUF".toByteArray()).putInt(3).putLong(100).putLong(1)
        file.putLong(20).put("general.architecture".toByteArray()).putInt(8).putLong(6).put("gemma3".toByteArray())
        store.add(Uri.fromFile(File(context.cacheDir, "mind.gguf").apply { writeBytes(file.array()) }), null) {}
        Unit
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
}

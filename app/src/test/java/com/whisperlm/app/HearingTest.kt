package com.whisperlm.app

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.database.DialogueEntity
import com.whisperlm.app.core.database.MnemeDatabase
import com.whisperlm.app.core.database.PersonEntity
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.data.ProcessedDialogue
import com.whisperlm.app.data.ProcessedLine
import com.whisperlm.app.data.ProcessedVoice
import com.whisperlm.app.data.encoded
import com.whisperlm.app.data.toWordMarks
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Line
import com.whisperlm.app.domain.WordMark
import com.whisperlm.app.ml.models.Ear
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.Word
import com.whisperlm.app.processing.Aligner
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** From the words that the ear is sure of, or not so sure of, to what is remembered of them. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class HearingTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val memory = Room.inMemoryDatabaseBuilder(context, MnemeDatabase::class.java).allowMainThreadQueries().build()
    private val dialogues = DialogueRepository(memory, AppFiles(context))

    @After fun close() = memory.close()

    // Words

    @Test fun everyWordKeepsItsMomentAndItsDoubt() {
        val marks = listOf(WordMark(0, 0.98f), WordMark(420, 0.31f), WordMark(73_510, 1f), WordMark(3_600_000, 0f))
        val back = marks.encoded().toWordMarks()
        assertEquals(marks.map { it.offsetMs }, back.map { it.offsetMs })
        for ((a, b) in marks zip back) assertEquals(a.confidence.coerceAtMost(0.95f), b.confidence, 0.0501f)
        assertTrue("".toWordMarks().isEmpty() && emptyList<WordMark>().encoded().isEmpty())
        assertTrue("something else".toWordMarks().isEmpty())
    }

    @Test fun aLineHasOneMarkForEachWord() {
        val heard = listOf(
            Word(1_000, 1_300, " Στις", 0.9f), Word(1_300, 1_700, " 12", 0.8f), Word(1_700, 1_800, ":30", 0.4f), Word(1_800, 2_100, " ", 0.1f),
            Word(2_100, 2_900, " το μεσημέρι.", 0.7f),
        )
        val line = Aligner.align(listOf(TranscriptSegment(1_000, 2_900, heard)), emptyList()).single()
        assertEquals("Στις 12:30 το μεσημέρι.", line.text)
        assertEquals(listOf(0 to 0.9f, 300 to 0.4f, 1_100 to 0.7f, 1_100 to 0.7f), line.words.map { it.offsetMs to it.confidence })
    }

    private val line = Line(1, 0, 10_000, 14_000, "Πάμε στην Αίγινα  αύριο.", listOf(WordMark(0, 0.9f), WordMark(400, 0.9f), WordMark(700, 0.2f), WordMark(3_000, 0.9f)))

    @Test fun wordsThatWereNotClearAreFoundInTheText() {
        assertEquals(listOf("Αίγινα"), line.doubtful.map { line.text.substring(it) })
        // Somebody has corrected the line, so there is nothing to doubt any more.
        assertTrue(line.copy(words = emptyList()).doubtful.isEmpty())
        assertTrue(line.copy(text = "Πάμε στην Αίγινα").doubtful.isEmpty())
    }

    @Test fun theTextLightsUpWhenItIsSaid() {
        assertEquals(0, line.saidUntil(9_000))
        assertEquals("Πάμε ", line.text.take(line.saidUntil(10_400)))
        assertEquals("Πάμε στην ", line.text.take(line.saidUntil(10_700)))
        // Nobody speaks between the third and the fourth word.
        assertEquals("Πάμε στην Αίγινα", line.text.take(line.saidUntil(12_500)))
        assertEquals(line.text, line.text.take(line.saidUntil(14_000)))
        val plain = line.copy(words = emptyList())
        assertEquals(line.text.length / 2, plain.saidUntil(12_000))
        assertTrue((10_000L..14_000L step 50).map { line.saidUntil(it) }.zipWithNext().all { (a, b) -> a <= b })
    }

    // Models

    private fun gguf(architecture: String, vararg more: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        fun number(value: Long, bytes: Int) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array(), 0, bytes)
        fun text(value: String) = value.toByteArray().let { number(it.size.toLong(), 8); out.write(it) }
        out.write("GGUF".toByteArray())
        number(3, 4)
        number(100, 8)
        number(1L + more.size, 8)
        for ((key, value) in listOf("general.architecture" to architecture) + more) {
            text(key)
            number(8, 4)
            text(value)
        }
        out.write(ByteArray(64))
        return out.toByteArray()
    }

    @Test fun modelsAreRecognisedByTheirFirstBytes() {
        assertEquals(ModelKind.Speech, ModelStore.kindOf(gguf("cohere_v2", "stt.variant" to "cohere-transcribe-2.0")))
        assertEquals(ModelKind.Chat, ModelStore.kindOf(gguf("gemma3", "general.name" to "Gemma 3")))
        // A speech model for another program would only fail later.
        assertNull(ModelStore.kindOf(gguf("parakeet", "stt.variant" to "parakeet-tdt")))
        val whisper = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putInt(0x67676d6c).putInt(51_866).array()
        assertEquals(ModelKind.Speech, ModelStore.kindOf(whisper))
        assertNull(ModelStore.kindOf("PK\u0003\u0004 not a model at all".toByteArray()))
        assertNull(ModelStore.kindOf(ByteArray(3)))
    }

    @Test fun theEarIsAsGoodAsItsModel() {
        fun speech(sharp: Boolean, active: Boolean = true) = ModelFile(ModelKind.Speech, File("a"), active, sharp)
        val chat = ModelFile(ModelKind.Chat, File("b"), true)
        assertEquals(Ear.None, Ear.of(listOf(chat), "el"))
        assertEquals(Ear.None, Ear.of(listOf(speech(true, active = false)), "el"))
        assertEquals(Ear.Dull, Ear.of(listOf(speech(false), speech(true, active = false), chat), "el"))
        assertEquals(Ear.Sharp, Ear.of(listOf(speech(true), chat), "el"))
        // For Albanian there is nothing better.
        assertEquals(Ear.Sharp, Ear.of(listOf(speech(false)), "sq"))
        for (model in Recommended.of(ModelKind.Speech)) assertEquals(model.title, "Cohere" in model.title, ModelStore.wasSharp(model.fileName))
    }

    // Memory

    private suspend fun recording(title: String) = dialogues.create(File("$title.wav"), title, 1_000, 60_000, ByteArray(4))

    private fun said(speaker: Int, from: Long, until: Long, text: String) = ProcessedLine(speaker, from, until, text, List(text.split(' ').size) { WordMark(it * 100, 0.75f) })

    private fun voices(n: Int) = List(n) { ProcessedVoice(it, null, 5_000, null) }

    @Test fun aRecordingIsListenedToAgainWithoutForgettingAnything() = runTest {
        val maria = memory.persons().insert(PersonEntity(name = "Μαρία"))
        val nikos = memory.persons().insert(PersonEntity(name = "Νίκος"))
        val first = recording("a")
        val second = recording("b")
        val third = recording("c")
        dialogues.saveResult(first, ProcessedDialogue("el", listOf(said(0, 0, 4_000, "παλιό κείμενο"), said(1, 5_000, 9_000, "της άλλης φωνής")), voices(2), "ggml-base.bin"))
        dialogues.assignSpeaker(first, 0, maria)
        dialogues.assignSpeaker(first, 1, nikos)
        dialogues.markFailed(third)

        // One has a text, one was never heard, one had failed.
        dialogues.hearAgain(listOf(first, second, third))
        assertEquals(listOf(DialogueState.Again, DialogueState.Waiting, DialogueState.Waiting), listOf(first, second, third).map { dialogues.observe(it).first()!!.state })
        assertEquals("What was never heard comes first", listOf(second, third, first), dialogues.waiting())
        assertEquals("The old text is still there", listOf("παλιό κείμενο", "της άλλης φωνής"), dialogues.observeLines(first).first().map { it.text })
        assertEquals(2, dialogues.memory.first().size)

        // Now the voices come in another order, and two more are found. One of them talks into the words of another.
        dialogues.saveResult(
            first,
            ProcessedDialogue("el", listOf(said(0, 5_000, 9_100, "της άλλης φωνής τώρα"), said(1, 100, 4_000, "νέο κείμενο"), said(2, 12_000, 14_000, "κάποιος ακόμα"), said(3, 8_600, 11_500, "κι άλλος ένας")), voices(4), "new.gguf"),
        )
        val again = dialogues.observe(first).first()!!
        assertEquals(DialogueState.Ready to "new.gguf", again.state to again.ear)
        assertEquals(listOf("Νίκος", "Μαρία", null, null), again.speakers.map { it.name })
        assertEquals(listOf("νέο κείμενο", "της άλλης φωνής τώρα", "κι άλλος ένας", "κάποιος ακόμα"), dialogues.observeLines(first).first().map { it.text })
        assertEquals(listOf(0, 100), dialogues.observeLines(first).first().first().words.map { it.offsetMs })
    }

    @Test fun theOldTextStaysWhenListeningAgainGoesWrong() = runTest {
        val ids = List(3) { recording("$it") }
        for (id in ids) dialogues.saveResult(id, ProcessedDialogue("el", listOf(said(0, 0, 1_000, "κείμενο")), voices(1), "ggml-base.bin"))
        dialogues.hearAgain(ids)
        dialogues.markFailed(ids[0])
        assertEquals(DialogueState.Ready, dialogues.observe(ids[0]).first()!!.state)
        assertEquals("Somebody changed their mind about the others", ids.drop(1).toSet(), dialogues.leaveAsTheyAre())
        assertEquals(List(3) { DialogueState.Ready }, ids.map { dialogues.observe(it).first()!!.state })
        assertTrue(dialogues.waiting().isEmpty())
        val never = recording("never")
        dialogues.markFailed(never)
        assertEquals(DialogueState.Failed, dialogues.observe(never).first()!!.state)
    }

    @Test fun aCorrectedLineIsNotDoubted() = runTest {
        val id = recording("a")
        dialogues.saveResult(id, ProcessedDialogue("el", listOf(said(0, 0, 1_000, "ένα δυο τρία")), voices(1)))
        val line = dialogues.observeLines(id).first().single()
        assertEquals(3, line.words.size)
        dialogues.editLine(line.id, "ένα δύο τρία τέσσερα")
        assertEquals("ένα δύο τρία τέσσερα" to 0, dialogues.observeLines(id).first().single().let { it.text to it.words.size })
    }

    /** The first version of the app is on phones, with conversations in it. */
    @Test fun conversationsOfTheFirstVersionAreStillThere() = runTest {
        val name = "first.db"
        context.deleteDatabase(name)
        val schema = JSONObject(File("schemas/com.whisperlm.app.core.database.MnemeDatabase/1.json").readText()).getJSONObject("database")
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile!!.mkdirs() }, null).use { old ->
            val tables = schema.getJSONArray("entities")
            for (i in 0 until tables.length()) {
                val table = tables.getJSONObject(i)
                fun create(it: JSONObject) = old.execSQL(it.getString("createSql").replace("\${TABLE_NAME}", table.getString("tableName")))
                create(table)
                table.optJSONArray("indices")?.let { for (j in 0 until it.length()) create(it.getJSONObject(j)) }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) old.execSQL(setup.getString(i))
            old.execSQL("INSERT INTO persons (id, name, relation, notes, is_self, created_at) VALUES (1, 'Μαρία', 'φίλη', '', 0, 5)")
            old.execSQL("INSERT INTO dialogues (id, title, audio_file, recorded_at, created_at, duration_ms, language, state, waveform) VALUES (7, 'Καφές', 'a.wav', 9, 9, 4000, 'el', 1, x'0102')")
            old.execSQL("INSERT INTO speakers (dialogue_id, speaker, person_id, speech_ms) VALUES (7, 0, 1, 3000)")
            old.execSQL("INSERT INTO segments (dialogue_id, speaker, start_ms, end_ms, text) VALUES (7, 0, 100, 3100, 'Τα λέμε αύριο.')")
            old.version = 1
        }
        val upgraded = Room.databaseBuilder(context, MnemeDatabase::class.java, name).allowMainThreadQueries().build()
        try {
            val repository = DialogueRepository(upgraded, AppFiles(context))
            val dialogue = repository.dialogues.first().single()
            assertEquals(listOf("Καφές", DialogueState.Ready, ""), listOf(dialogue.title, dialogue.state, dialogue.ear))
            assertEquals("Μαρία", dialogue.speakers.single().name)
            val line = repository.observeLines(7).first().single()
            assertEquals("Τα λέμε αύριο." to 0, line.text to line.words.size)
            assertEquals(DialogueEntity.STATE_READY, repository.get(7)!!.state)
        } finally {
            upgraded.close()
            context.deleteDatabase(name)
        }
    }
}

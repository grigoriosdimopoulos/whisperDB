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
import com.whisperlm.app.domain.Heard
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
import com.whisperlm.app.ui.screens.dialogue.NoWords
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        // What an older version left without a word waits to be listened to again with nothing to keep:
        // when that goes wrong, it has failed and says so, and can be tried again.
        val wordless = recording("wordless")
        memory.openHelper.writableDatabase.execSQL("UPDATE dialogues SET state = ${DialogueEntity.STATE_AGAIN} WHERE id = $wordless")
        assertEquals(DialogueState.Again, dialogues.observe(wordless).first()!!.state)
        dialogues.markFailed(wordless)
        assertEquals(DialogueState.Failed, dialogues.observe(wordless).first()!!.state)
        dialogues.hearAgain(listOf(wordless))
        assertEquals(listOf(wordless), dialogues.waiting())
    }

    @Test fun aCorrectedLineIsNotDoubted() = runTest {
        val id = recording("a")
        dialogues.saveResult(id, ProcessedDialogue("el", listOf(said(0, 0, 1_000, "ένα δυο τρία")), voices(1)))
        val line = dialogues.observeLines(id).first().single()
        assertEquals(3, line.words.size)
        dialogues.editLine(line.id, "ένα δύο τρία τέσσερα")
        assertEquals("ένα δύο τρία τέσσερα" to 0, dialogues.observeLines(id).first().single().let { it.text to it.words.size })
    }

    // Not a word

    /** Thirteen minutes in a noisy room: the detector heard somebody for three seconds, the model was given all of it and wrote nothing. */
    private val noisy = Heard(776_000, 776_000, 2_800, 0, 23, 23, 0, -39, 0, clear = false, twice = false)

    @Test fun aHearingWithoutWordsNeverTakesThePlaceOfAText() = runTest {
        val id = recording("a")
        assertTrue(dialogues.saveResult(id, ProcessedDialogue("el", listOf(said(0, 0, 1_000, "παλιό κείμενο")), voices(1), "ggml-base.bin")))
        dialogues.hearAgain(listOf(id))
        assertEquals(DialogueState.Again, dialogues.observe(id).first()!!.state)

        assertFalse("Nothing was stored", dialogues.saveResult(id, ProcessedDialogue("el", emptyList(), emptyList(), "new.gguf", noisy)))
        val kept = dialogues.observe(id).first()!!
        assertEquals("It is as it was before", listOf(DialogueState.Ready, null, 1), listOf(kept.state, kept.heard, kept.speakers.size))
        assertEquals(listOf("παλιό κείμενο"), dialogues.observeLines(id).first().map { it.text })
        assertTrue("And nobody tries again by themselves", dialogues.waiting().isEmpty())
        // The sharper ear has listened: the workshop does not offer this recording to it for ever.
        assertEquals("new.gguf", kept.ear)
        assertTrue(ModelStore.wasSharp(kept.ear))

        // An older ear that finds nothing changes nothing at all.
        dialogues.hearAgain(listOf(id))
        assertFalse(dialogues.saveResult(id, ProcessedDialogue("el", emptyList(), emptyList(), "ggml-base.bin", noisy)))
        assertEquals(DialogueState.Ready to "new.gguf", dialogues.observe(id).first()!!.let { it.state to it.ear })
    }

    @Test fun whatBecameOfTheSoundIsRemembered() = runTest {
        val id = recording("a")
        assertTrue(dialogues.saveResult(id, ProcessedDialogue("", emptyList(), emptyList(), "new.gguf", noisy)))
        val wordless = dialogues.observe(id).first()!!
        assertEquals(listOf(DialogueState.Ready, "new.gguf", noisy), listOf(wordless.state, wordless.ear, wordless.heard))
        assertTrue(dialogues.observeLines(id).first().isEmpty())

        // Listened to again, and this time there are words.
        val better = noisy.copy(wordless = 2, words = 3)
        assertTrue(dialogues.saveResult(id, ProcessedDialogue("el", listOf(said(0, 0, 1_000, "ένα δυο τρία")), voices(1), "new.gguf", better)))
        assertEquals(better, dialogues.observe(id).first()!!.heard)
    }

    @Test fun theNumbersOfTheEngineKeepTheirMeaning() {
        // The order in which stt_jni.cpp sends them.
        val numbers = longArrayOf(776_000, 700_000, 2_800, 76_000, 23, 21, 14, -39, -27, 1, 1, 1)
        val heard = Heard.of(numbers)!!
        assertEquals(Heard(776_000, 700_000, 2_800, 76_000, 23, 21, 14, -39, -27, clear = true, twice = true, noisy = true), heard)
        assertEquals(heard, Heard.decode(heard.encoded()))
        assertEquals(heard.copy(clear = false, noisy = false), Heard.of(numbers.copyOf().also { it[9] = 0; it[11] = 0 }))
        assertEquals(noisy, Heard.decode(noisy.encoded()))
        assertNull("Too few numbers", Heard.of(LongArray(11)))
        assertNull("What an older version stored", Heard.decode(""))
        assertNull("What a newer version stored", Heard.decode("2 " + noisy.encoded().substringAfter(' ')))
        assertNull(Heard.decode("1 12 x"))
    }

    @Test fun silenceNoiseAndDeletedLinesAreToldApart() {
        val mute = Heard(60_000, 0, 0, 60_000, 0, 0, 0, -120, 0, clear = false, twice = false)
        assertTrue(mute.mute && mute.whole && !noisy.mute && noisy.whole)
        assertFalse("Half a recording of zeros is no mute recording", mute.copy(silentMs = 30_000).mute)
        assertFalse(noisy.copy(listenedMs = 40_000).whole)

        assertEquals("Η ηχογράφηση δεν έχει ήχο", NoWords.about(mute, sharpEar = true).title)
        assertEquals("Η ηχογράφηση δεν έχει ήχο", NoWords.about(mute, sharpEar = false).title)

        val all = NoWords.about(noisy, sharpEar = true)
        assertEquals("Δεν ξεχώρισα λόγια", all.title)
        assertTrue(all.body, all.body.startsWith("Άκουσα ολόκληρη την ηχογράφηση") && "θόρυβο" in all.body)
        assertEquals("Διάρκεια 12:56 · στο μοντέλο 12:56 σε 23 κομμάτια · ανιχνευτής φωνής 0:02 · στάθμη -39 dB", all.detail)
        assertTrue(NoWords.about(noisy.copy(voiceDb = -27, twice = true), true).detail!!.endsWith("στάθμη -39 dB, φωνές -27 dB · δεύτερη ακρόαση"))
        // Most of it is a microphone that was shut off: that is said first, and the numbers show it.
        val cutOff = NoWords.about(noisy.copy(listenedMs = 190_000, silentMs = 586_000, pieces = 6, wordless = 6), sharpEar = true)
        assertTrue(cutOff.body, cutOff.body.startsWith("Σε 9:46 από τα 12:56 δεν υπάρχει καθόλου ήχος") && "θόρυβο" !in cutOff.body)
        assertTrue(cutOff.detail, "στο μοντέλο 3:10 σε 6 κομμάτια · ανιχνευτής φωνής 0:02 · χωρίς ήχο 9:46 ·" in cutOff.detail!!)
        assertTrue(NoWords.about(noisy.copy(listenedMs = 700_000, silentMs = 76_000), true).body.startsWith("Άκουσα ολόκληρη την ηχογράφηση"))
        // The engine found voices, no louder than the noise around them: then that is the reason given.
        val buried = NoWords.about(noisy.copy(voiceMs = 600_000, voiceDb = -36, noisy = true), sharpEar = true).body
        assertTrue(buried, buried.startsWith("Άκουσα ολόκληρη την ηχογράφηση") && buried.endsWith("όσο δυνατός όσο οι φωνές.") && "σιγανή" !in buried)

        // Whisper is given only what the detector takes for a voice.
        val deaf = NoWords.about(noisy.copy(listenedMs = 0, voiceMs = 0, pieces = 0, wordless = 0), sharpEar = false)
        assertTrue(deaf.body, "Ο ανιχνευτής φωνής δεν άκουσε κανέναν" in deaf.body && "Cohere Transcribe" in deaf.body)
        val some = NoWords.about(noisy.copy(listenedMs = 42_000, voiceMs = 42_000, pieces = 1), sharpEar = false)
        assertTrue(some.body, "0:42" in some.body && "Cohere Transcribe" in some.body)
        // In a noise as loud as the voices it is not even given what the detector hears when the sound is turned up:
        // the detector did hear voices, and nothing went to the model.
        val drowned = noisy.copy(listenedMs = 0, voiceMs = 700_000, voiceDb = -36, pieces = 0, wordless = 0, noisy = true)
        assertFalse(drowned.spoken)
        val loud = NoWords.about(drowned, sharpEar = false)
        assertTrue(loud.body, "όσο δυνατός όσο οι φωνές" in loud.body && "Cohere Transcribe" in loud.body)
        // Voices that it was not sure of, or that are drowned in one part of it only: nothing is said about all of it.
        val unsure = NoWords.about(drowned.copy(noisy = false), sharpEar = false).body
        assertTrue(unsure, "κάτι σαν φωνή σε 11:40" in unsure && "όσο δυνατός" !in unsure && "δεν άκουσε τίποτα καθαρά. Το Cohere Transcribe" in unsure)
        // Three seconds of it went to the model: the reason is the same, and what was given is said.
        val little = NoWords.about(drowned.copy(listenedMs = 2_800, pieces = 1, wordless = 1), sharpEar = false)
        assertTrue(little.body, "όσο δυνατός όσο οι φωνές" in little.body && "ακούει καθαρά, εδώ 0:02, και σε αυτά δεν έγραψε λόγια." in little.body)
        assertTrue(little.detail, "στο μοντέλο 0:02 σε 1 κομμάτι · ανιχνευτής φωνής 11:40" in little.detail!!)
        // For a language that the sharper model does not know, nobody is sent to it.
        for (heard in listOf(drowned, noisy.copy(listenedMs = 0, voiceMs = 0, pieces = 0, wordless = 0), noisy.copy(listenedMs = 42_000, voiceMs = 42_000, pieces = 1))) {
            val unknown = NoWords.about(heard, sharpEar = false, sharpKnows = false)
            assertTrue(unknown.body, "Cohere" !in unknown.body && "Εργαστήριον" !in unknown.body && unknown.body.endsWith("."))
            assertTrue("Cohere Transcribe" in NoWords.about(heard, sharpEar = false).body)
        }

        // Clear voices for minutes, and not a word: that is not the fault of the recording.
        val clear = noisy.copy(voiceMs = 550_000, voiceDb = -31, quietDb = -62, clear = true)
        assertTrue(clear.spoken && !noisy.spoken && !clear.copy(voiceMs = 20_000).spoken && clear.copy(totalMs = 10_000, voiceMs = 3_000).spoken)
        // Nine minutes of voices in a loud noise, then a quiet room: against that quiet the voices look clear,
        // but they were kept from Whisper. A model that was given nothing is not to blame for writing nothing.
        val kept = clear.copy(listenedMs = 0, pieces = 0, wordless = 0, noisy = true)
        assertFalse(kept.spoken)
        assertTrue("όσο δυνατός όσο οι φωνές" in NoWords.about(kept, sharpEar = false).body)
        for (sharp in listOf(true, false)) {
            val broken = NoWords.about(clear, sharp)
            assertEquals("Το μοντέλο δεν έγραψε τίποτα", broken.title)
            assertTrue(broken.body, "9:10 από τα 12:56" in broken.body && "φταίει το μοντέλο" in broken.body)
        }

        // Somebody deleted every line: words were written, and none is left.
        assertEquals("Δεν έχει μείνει κείμενο", NoWords.about(noisy.copy(words = 12), true).title)
        // Also when nearly all of the recording is a microphone that was shut off.
        assertEquals("Δεν έχει μείνει κείμενο", NoWords.about(mute.copy(totalMs = 1_800_000, silentMs = 1_780_000, listenedMs = 20_000, words = 14), true).title)
        // An older version listened, and did not say what it did.
        assertNull(NoWords.about(null, true).detail)
    }

    // Older versions

    /** A database as an older version of the app left it on a phone. */
    private fun left(name: String, version: Int, fill: (SQLiteDatabase) -> Unit) {
        context.deleteDatabase(name)
        val schema = JSONObject(File("schemas/com.whisperlm.app.core.database.MnemeDatabase/$version.json").readText()).getJSONObject("database")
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
            fill(old)
            old.version = version
        }
    }

    /** The first version of the app is on phones, with conversations in it. */
    @Test fun conversationsOfTheFirstVersionAreStillThere() = runTest {
        val name = "first.db"
        left(name, 1) { old ->
            old.execSQL("INSERT INTO persons (id, name, relation, notes, is_self, created_at) VALUES (1, 'Μαρία', 'φίλη', '', 0, 5)")
            old.execSQL("INSERT INTO dialogues (id, title, audio_file, recorded_at, created_at, duration_ms, language, state, waveform) VALUES (7, 'Καφές', 'a.wav', 9, 9, 4000, 'el', 1, x'0102')")
            old.execSQL("INSERT INTO speakers (dialogue_id, speaker, person_id, speech_ms) VALUES (7, 0, 1, 3000)")
            old.execSQL("INSERT INTO segments (dialogue_id, speaker, start_ms, end_ms, text) VALUES (7, 0, 100, 3100, 'Τα λέμε αύριο.')")
            old.execSQL("INSERT INTO dialogues (id, title, audio_file, recorded_at, created_at, duration_ms, language, state, waveform) VALUES (8, 'Στο συνεργείο', 'b.wav', 8, 8, 4000, 'el', 1, x'0102')")
        }
        val upgraded = Room.databaseBuilder(context, MnemeDatabase::class.java, name).allowMainThreadQueries().build()
        try {
            val repository = DialogueRepository(upgraded, AppFiles(context))
            val dialogue = repository.dialogues.first().first()
            assertEquals(listOf("Καφές", DialogueState.Ready, "", null), listOf(dialogue.title, dialogue.state, dialogue.ear, dialogue.heard))
            assertEquals("Μαρία", dialogue.speakers.single().name)
            val line = repository.observeLines(7).first().single()
            assertEquals("Τα λέμε αύριο." to 0, line.text to line.words.size)
            assertEquals(DialogueEntity.STATE_READY, repository.get(7)!!.state)
            assertEquals("What came out without a word is listened to once more", listOf(8L), repository.waiting())
            assertEquals(DialogueEntity.STATE_AGAIN, repository.get(8)!!.state)
        } finally {
            upgraded.close()
            context.deleteDatabase(name)
        }
    }

    /**
     * Up to 2.1 a recording in which the voice detector heard nobody was put aside as
     * silent. Those are listened to again, after whatever is new, and only as long as
     * somebody wants it; nothing else changes.
     */
    @Test fun whatTheSecondVersionCalledSilentIsListenedToAgain() = runTest {
        val name = "second.db"
        left(name, 2) { old ->
            fun dialogue(id: Int, title: String, audio: String?, state: Int) = old.execSQL(
                "INSERT INTO dialogues (id, title, audio_file, recorded_at, created_at, duration_ms, language, state, waveform, ear) VALUES (?, ?, ?, ?, 9, 776000, 'el', ?, x'0102', 'cohere-2b.gguf')",
                arrayOf<Any?>(id, title, audio, 100 - id, state),
            )
            dialogue(1, "Με λόγια", "1.wav", 1)
            old.execSQL("INSERT INTO speakers (dialogue_id, speaker, person_id, speech_ms) VALUES (1, 0, NULL, 3000)")
            old.execSQL("INSERT INTO segments (dialogue_id, speaker, start_ms, end_ms, text, words) VALUES (1, 0, 100, 3100, 'Τα λέμε αύριο.', '0.9 a.9 k.9')")
            dialogue(2, "Αντρέας υδραυλικός", "2.wav", 1)
            dialogue(3, "Χωρίς τον ήχο της", null, 1)
            dialogue(4, "Απέτυχε", "4.wav", 2)
            dialogue(5, "Περίμενε ήδη", "5.wav", 0)
            dialogue(6, "Με λόγια, για δεύτερη ακρόαση", "6.wav", 3)
            old.execSQL("INSERT INTO segments (dialogue_id, speaker, start_ms, end_ms, text) VALUES (6, 0, 100, 3100, 'Καλημέρα.')")
            // Somebody deleted its lines: the voices are still there, and nobody asked for the text to come back.
            dialogue(7, "Με σβησμένες γραμμές", "7.wav", 1)
            old.execSQL("INSERT INTO speakers (dialogue_id, speaker, person_id, speech_ms) VALUES (7, 0, NULL, 3000)")
            dialogue(8, "Στο συνεργείο", "8.wav", 1)
        }
        val upgraded = Room.databaseBuilder(context, MnemeDatabase::class.java, name).allowMainThreadQueries().build()
        try {
            val repository = DialogueRepository(upgraded, AppFiles(context))
            val states = repository.dialogues.first().associate { it.id to it.state }
            assertEquals(
                mapOf(
                    1L to DialogueState.Ready, 2L to DialogueState.Again, 3L to DialogueState.Ready, 4L to DialogueState.Failed, 5L to DialogueState.Waiting,
                    6L to DialogueState.Again, 7L to DialogueState.Ready, 8L to DialogueState.Again,
                ),
                states,
            )
            assertEquals("What nobody has listened to yet comes first", listOf(5L, 2L, 6L, 8L), repository.waiting())
            val kept = repository.dialogues.first().first { it.id == 1L }
            assertEquals(listOf("cohere-2b.gguf", null, 1), listOf(kept.ear, kept.heard, kept.speakers.size))
            assertEquals(3, repository.observeLines(1).first().single().words.size)

            // Once it has been listened to with this version, it is left alone.
            assertTrue(repository.saveResult(2, ProcessedDialogue("", emptyList(), emptyList(), "cohere-2b.gguf", noisy)))
            assertEquals(DialogueState.Ready to noisy, repository.dialogues.first().first { it.id == 2L }.let { it.state to it.heard })
            assertEquals(listOf(5L, 6L, 8L), repository.waiting())

            // And whoever has heard enough can say so: the rest stay as they are.
            assertEquals(setOf(6L, 8L), repository.leaveAsTheyAre())
            assertEquals(listOf(5L), repository.waiting())
            assertEquals(DialogueState.Ready to null, repository.dialogues.first().first { it.id == 8L }.let { it.state to it.heard })
        } finally {
            upgraded.close()
            context.deleteDatabase(name)
        }
    }
}

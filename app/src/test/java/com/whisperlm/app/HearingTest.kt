package com.whisperlm.app

import android.app.Application
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.WorkClock
import com.whisperlm.app.core.database.DialogueEntity
import com.whisperlm.app.core.database.MnemeDatabase
import com.whisperlm.app.core.database.PersonEntity
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNote
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.data.DialogueRepository
import com.whisperlm.app.data.ProcessedDialogue
import com.whisperlm.app.data.ProcessedLine
import com.whisperlm.app.data.ProcessedVoice
import com.whisperlm.app.data.encoded
import com.whisperlm.app.data.toWordMarks
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Heard
import com.whisperlm.app.domain.Line
import com.whisperlm.app.domain.Trial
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
import com.whisperlm.app.ui.screens.dialogue.listenerOf
import com.whisperlm.app.ui.screens.dialogue.standIn
import com.whisperlm.app.ui.screens.dialogue.workOf
import com.whisperlm.app.ui.screens.workshop.PickFromDownloads
import com.whisperlm.app.ui.screens.workshop.paceInWords
import com.whisperlm.app.ui.screens.workshop.writtenWorse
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
        val all = listOf("general.architecture" to architecture).filter { architecture.isNotEmpty() } + more
        number(all.size.toLong(), 8)
        for ((key, value) in all) {
            text(key)
            number(8, 4)
            text(value)
        }
        out.write(ByteArray(64))
        return out.toByteArray()
    }

    @Test fun modelsAreRecognisedByTheirFirstBytes() {
        assertEquals(ModelKind.Speech, ModelStore.kindOf(cohere()))
        assertEquals(ModelKind.Chat, ModelStore.kindOf(gguf("gemma3", "general.name" to "Gemma 3")))
        // A speech model for another program would only fail later.
        assertNull(ModelStore.kindOf(gguf("parakeet", "stt.variant" to "parakeet-tdt")))
        assertNull("For transcribe.cpp, of a kind that no list names", ModelStore.kindOf(gguf("zipformer", "stt.variant" to "zipformer-tiny")))
        assertNull("The same network without the numbers that are read here", ModelStore.kindOf(gguf("cohere_v2", "stt.variant" to "2.0")))
        assertNull("It says how its sound is to be prepared", ModelStore.kindOf(gguf("nobody-knows-it", "frontend.sample_rate" to "16000")))
        assertNull("It says nothing about itself, as some give Whisper out", ModelStore.kindOf(gguf("")))
        assertEquals("The second part of a chat model says that much", ModelKind.Chat, ModelStore.kindOf(gguf("", "split.no" to "1", "split.count" to "3")))
        // The same Cohere Transcribe as other programs want it, often under the very same file name: no chat model either.
        for (other in listOf("cohere_asr_v2", "clip", "cohere-transcribe-v2", "cohere-transcribe", "audiocpp", "cohere-draft", "whisper", "Canary-1B", "sensevoice_asr", "parakeet", "cohere-transcribe-v3", "wav2vec2", "moonshine", "gemma4-assistant")) {
            assertNull(other, ModelStore.kindOf(gguf(other)))
        }
        // None of the words that give a hearing model away swallows a chat model, one of the same house included.
        for (mind in listOf("llama", "gemma3", "gemma3n", "gemma4", "qwen2", "phi3", "mistral", "command-r", "cohere2", "t5")) assertEquals(mind, ModelKind.Chat, ModelStore.kindOf(gguf(mind)))
        val whisper = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putInt(0x67676d6c).putInt(51_866).array()
        assertEquals(ModelKind.Speech, ModelStore.kindOf(whisper))
        assertNull(ModelStore.kindOf("PK\u0003\u0004 not a model at all".toByteArray()))
        assertNull(ModelStore.kindOf(ByteArray(3)))

        // What the person is told about a file that is not taken. The suggestions stand where it is said: nobody is sent elsewhere.
        assertTrue(ModelStore.refusal(gguf("clip")).startsWith("Αυτό το αρχείο είναι συμπλήρωμα ενός μοντέλου"))
        for (other in listOf("cohere_asr_v2", "cohere-draft", "whisper")) assertTrue(other, ModelStore.refusal(gguf(other)).startsWith("Αυτό το μοντέλο ακοής είναι γραμμένο για άλλο πρόγραμμα"))
        // The half that listens, of a Cohere Transcribe for llama.cpp: nobody is told to fetch the other half, which cannot be read either.
        assertTrue(ModelStore.refusal(gguf("clip", "clip.projector_type" to "cohere_asr")).startsWith("Αυτό το μοντέλο ακοής είναι γραμμένο για άλλο πρόγραμμα"))
        for (other in listOf("PK\u0003\u0004 not a model at all".toByteArray(), ByteArray(3))) assertTrue(ModelStore.refusal(other).startsWith("Αυτό το αρχείο δεν είναι μοντέλο"))
        assertTrue(listOf(gguf("clip"), gguf("cohere_asr_v2"), ByteArray(3)).none { "Εργαστήρι" in ModelStore.refusal(it) })
    }

    /** The first bytes of the one kind of Cohere Transcribe that is read here. */
    private fun cohere(vararg more: Pair<String, String>) = gguf("cohere_v2", "stt.variant" to "cohere-transcribe-2.0", "stt.cohere_v2.encoder.ffn_act" to "swiglu_silu", *more)

    @Test fun aFileIsStoredUnderANameThatSaysWhatItIs() {
        // Some browsers give files another ending.
        assertEquals("gemma.gguf", ModelStore.nameFor("gemma", ModelKind.Chat, gguf = true, bytes = 720_425_600))
        assertEquals("gemma.bin.gguf", ModelStore.nameFor("gemma.bin", ModelKind.Chat, gguf = true, bytes = 720_425_600))
        assertEquals("gemma.gguf", ModelStore.nameFor("gemma.gguf", ModelKind.Chat, gguf = true, bytes = 720_425_600))
        assertEquals("ggml-small.bin", ModelStore.nameFor("ggml-small.bin", ModelKind.Speech, gguf = false, bytes = 487_601_967))
        // The small Cohere Transcribe says so, whatever it was called: once the file is gone, its texts are judged by this name.
        assertEquals("greek-nano.gguf", ModelStore.nameFor("greek.gguf", ModelKind.Speech, gguf = true, bytes = 334_728_224))
        assertEquals("msf_1000012345-nano.gguf", ModelStore.nameFor("msf_1000012345", ModelKind.Speech, gguf = true, bytes = 334_728_224))
        assertEquals("My-Nano.gguf", ModelStore.nameFor("My-Nano.gguf", ModelKind.Speech, gguf = true, bytes = 334_728_224))
        assertEquals("other.gguf", ModelStore.nameFor("other.gguf", ModelKind.Speech, gguf = true, bytes = 1_660_023_168))
        // One of the suggestions gets its own name back, whatever a browser made of it, and is then not stored twice.
        for (given in listOf("cohere-transcribe-2.0-Q4_K_M _1_.gguf", "cohere-transcribe-2.0-Q4_K_M.bin", "cohere-transcribe-2.0-Q4_K_M.gguf.bin", "cohere-transcribe-2.0-Q4_K_M")) {
            assertEquals(given, "cohere-transcribe-2.0-Q4_K_M.gguf", ModelStore.nameFor(given, ModelKind.Speech, gguf = true, bytes = 1_404_711_296))
            assertEquals("$given of another size", given.removeSuffix(".gguf") + ".gguf", ModelStore.nameFor(given, ModelKind.Speech, gguf = true, bytes = 1_404_711_297))
        }
        assertEquals("ggml-large-v3-turbo-q5_0.bin", ModelStore.nameFor("ggml-large-v3-turbo-q5_0-1.bin", ModelKind.Speech, gguf = false, bytes = 574_041_195))
        // Whisper under the ending of the others would be taken for one of them once the file is gone.
        assertEquals("ggml-small.bin", ModelStore.nameFor("ggml-small.gguf", ModelKind.Speech, gguf = false, bytes = 487_601_967))
        // The file and its name then say the same about how well it hears, for every size and every name.
        for (given in listOf("greek.gguf", "x", "My-Nano.gguf", "cohere-transcribe-2.0-Q4_K_M.gguf", "cohere-transcribe-2.0-nano-Q4_K_M _1_.gguf")) {
            for (bytes in listOf(59_707_625L, 334_728_224L, 999_999_999L, 1_000_000_000L, 1_404_711_296L)) {
                val name = ModelStore.nameFor(given, ModelKind.Speech, gguf = true, bytes = bytes)
                assertEquals("$given $bytes", Recommended.rank(name), Recommended.rank(onThePhone(name, bytes)))
            }
        }

        // When the model in use is deleted, the best ear that is left takes over, and not whatever the folder lists first.
        val left = listOf(onThePhone("ggml-large-v3-turbo-q5_0.bin", 574_041_195), onThePhone("zeta-nano.gguf", 334_728_224), onThePhone("Other-nano.gguf", 334_728_224))
        assertEquals("Other-nano.gguf", ModelStore.successor(left)?.name)
        assertEquals("cohere-transcribe-2.0-Q4_K_M.gguf", ModelStore.successor(left + onThePhone("cohere-transcribe-2.0-Q4_K_M.gguf", 1_404_711_296))?.name)
        assertEquals("ggml-large-v3-turbo-q5_0.bin", ModelStore.successor(left.take(1))?.name)
        assertNull(ModelStore.successor(emptyList()))
        assertEquals("A.gguf", ModelStore.successor(listOf("b.gguf", "A.gguf", "c.gguf").map { ModelFile(ModelKind.Chat, File(it), false) })?.name)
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

    @Test fun whatIsSuggestedCanBeFetchedAndToldApart() {
        val all = Recommended.all
        assertEquals(all.size, all.map { it.fileName }.toSet().size)
        assertEquals(all.size, all.map { it.title }.toSet().size)
        for (model in all) {
            // The name of the file is the end of the address: a question mark there would become part of it.
            assertTrue(model.url, model.url.startsWith("https://huggingface.co/") && "/resolve/main/" in model.url && '?' !in model.url)
            assertTrue(model.fileName, model.fileName.endsWith(".gguf") || model.fileName.endsWith(".bin"))
            assertTrue(model.title, model.bytes > 30_000_000 && model.why.endsWith("."))
        }
        val hearing = Recommended.of(ModelKind.Speech)
        // The best comes first, whoever is shown to everybody has been measured, and nobody is ranked above one that makes fewer mistakes.
        assertEquals(hearing.sortedBy { it.rank }, hearing)
        assertEquals(hearing.mapNotNull { it.errors }.sorted(), hearing.mapNotNull { it.errors })
        assertTrue(hearing.first().first && hearing.filter { it.first }.all { it.errors != null })
        for (model in hearing) {
            assertEquals(model.title, model.whisper, model.fileName.endsWith(".bin"))
            assertEquals(model.title, model.rank, Recommended.rank(model.fileName))
            assertEquals(model.title, Recommended.title(model.fileName))
        }
        // For a language that only Whisper knows there is something to offer.
        assertTrue(hearing.any { it.whisper })
        assertTrue(Recommended.of(ModelKind.Chat).all { it.first })
        // Whisper, which is left far behind in Greek, is not among those shown to everybody.
        assertTrue(hearing.none { it.whisper && it.first })
        // What the words of the catalogue say about the numbers: «τα διπλάσια λάθη».
        assertEquals(2.0, known("cohere-transcribe-2.0-nano-Q4_K_M.gguf").errors!!.toDouble() / known("cohere-transcribe-2.0-Q4_K_M.gguf").errors!!, 0.3)
        // The guide says of every model what the app says: its address, its size and its mistakes.
        val guide = File("../SETUP.md").readText()
        for (model in all) assertTrue(model.title, "[${model.title}](${model.url}) | ${model.size} | ${model.errors ?: ""}".trimEnd() in guide)
        // The copy that a browser numbers is the same model, and is nobody else's.
        for (model in all) {
            val stem = model.fileName.substringBeforeLast('.')
            val copy = ModelFile(model.kind, object : File("/models/$stem _1_.${model.fileName.substringAfterLast('.')}") { override fun length() = model.bytes }, true, model.fileName.endsWith(".gguf") && model.kind == ModelKind.Speech)
            assertEquals(copy.name, model, Recommended.of(copy))
            if (model.kind == ModelKind.Speech) assertEquals(copy.name, model.title to model.rank, Recommended.title(copy.name) to Recommended.rank(copy.name))
        }
    }

    @Test fun theFilePickerOpensWhereBrowsersLeaveTheirDownloads() {
        val intent = PickFromDownloads().createIntent(context, arrayOf("*/*"))
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
        assertEquals("*/*", intent.type)
        assertTrue(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        @Suppress("DEPRECATION") val start = intent.getParcelableExtra<Uri>(DocumentsContract.EXTRA_INITIAL_URI)
        assertEquals("content://com.android.externalstorage.documents/document/primary%3ADownload", start.toString())
    }

    private fun onThePhone(name: String, bytes: Long, sharp: Boolean = name.endsWith(".gguf"), active: Boolean = false) =
        ModelFile(ModelKind.Speech, object : File("/models/$name") { override fun length() = bytes }, active, sharp)

    /** A suggestion by the name of its file: the order of the catalogue may change. */
    private fun known(file: String) = Recommended.all.single { it.fileName == file }

    @Test fun aModelOnThePhoneIsKnownForWhatItIs() {
        val large = known("cohere-transcribe-2.0-Q4_K_M.gguf")
        val nano = known("cohere-transcribe-2.0-nano-Q4_K_M.gguf")
        val turbo = known("ggml-large-v3-turbo-q5_0.bin")
        assertEquals(nano, Recommended.of(onThePhone(nano.fileName, nano.bytes)))
        // A browser that had seen the name before adds a number to it, and the app keeps no brackets.
        for (name in listOf("cohere-transcribe-2.0-nano-Q4_K_M _1_.gguf", "cohere-transcribe-2.0-nano-Q4_K_M-1.gguf")) assertEquals(name, nano, Recommended.of(onThePhone(name, nano.bytes)))
        assertEquals(turbo, Recommended.of(onThePhone("ggml-large-v3-turbo-q5_0 _2_.bin", turbo.bytes)))
        assertNull("Another model under a similar name", Recommended.of(onThePhone("cohere-transcribe-2.0-nano-Q4_K_M-catalan.gguf", nano.bytes + 4_096)))
        assertNull("Another model of the very same size", Recommended.of(onThePhone("cohere-transcribe-2.0-nano-greek-Q4_K_M.gguf", nano.bytes)))
        assertNull("A numbered name alone is not believed", Recommended.of(onThePhone("cohere-transcribe-2.0-nano-Q4_K_M _1_.gguf", nano.bytes + 4_096)))
        assertEquals("The very name is believed whatever the size", nano, Recommended.of(onThePhone(nano.fileName, 123)))
        // A browser that does not know the ending writes ".bin" behind it or in its place, and the app then adds ".gguf" once more.
        for (name in listOf("cohere-transcribe-2.0-Q4_K_M.bin.gguf", "cohere-transcribe-2.0-Q4_K_M.gguf.bin.gguf", "cohere-transcribe-2.0-Q4_K_M _1_.bin.gguf")) {
            assertEquals(name, large, Recommended.of(onThePhone(name, large.bytes)))
            assertEquals(name, large.title to Recommended.LARGE, Recommended.title(name) to Recommended.rank(name))
            assertNull("$name of another size", Recommended.of(onThePhone(name, large.bytes - 1)))
        }
        assertNull("Whisper files end in .bin as they are", Recommended.of(onThePhone("ggml-large-v3-turbo-q5_0.bin.bin", turbo.bytes, sharp = false)))
        assertNull("An ear is not offered as a mind", Recommended.of(onThePhone(nano.fileName, nano.bytes).copy(kind = ModelKind.Chat)))
        assertEquals("Cohere Transcribe 2", Recommended.title(onThePhone(large.fileName, large.bytes)))
        assertEquals("cohere-transcribe-2.0-nano-greek-Q4_K_M", Recommended.title(onThePhone("cohere-transcribe-2.0-nano-greek-Q4_K_M.gguf", nano.bytes)))

        // How well it hears: what is known by name, and what a stranger is by its kind and its size.
        assertEquals(listOf(Recommended.LARGE, Recommended.NANO, Recommended.WHISPER), listOf(large, nano, turbo).map { Recommended.rank(onThePhone(it.fileName, it.bytes)) })
        assertEquals(Recommended.NANO, Recommended.rank(onThePhone("greek.gguf", 527_797_280)))
        assertEquals(Recommended.LARGE, Recommended.rank(onThePhone("other.gguf", 1_660_023_168)))
        assertEquals(Recommended.WHISPER, Recommended.rank(onThePhone("ggml-small.bin", 487_601_967)))
        // Of the one that wrote a text only the name is left.
        assertEquals(
            listOf(Recommended.WHISPER, Recommended.WHISPER, Recommended.NANO, Recommended.LARGE, Recommended.NANO),
            listOf("", "ggml-base.bin", "My-Nano.gguf", "new.gguf", "cohere-transcribe-2.0-nano-Q4_K_M _1_.gguf").map { Recommended.rank(it) },
        )
        assertEquals(
            listOf("ggml-base", nano.title, nano.title, "cohere-transcribe-2.0-nano-Q4_K_M-catalan", "cohere-transcribe-2.0-nano-Q4_K_M_v2", ""),
            listOf("ggml-base.bin", "cohere-transcribe-2.0-nano-Q4_K_M _1_.gguf", "cohere-transcribe-2.0-nano-Q4_K_M_12_.gguf", "cohere-transcribe-2.0-nano-Q4_K_M-catalan.gguf", "cohere-transcribe-2.0-nano-Q4_K_M_v2.gguf", "").map { Recommended.title(it) },
        )
        // The one in use is never thought better than its name says: what it is offered, it is not offered twice.
        for (name in listOf("small.gguf", "cohere-transcribe-2.0-Q4_K_M _1_.gguf", "cohere-transcribe-2.0-Q4_K_M.bin.gguf", "cohere-transcribe-2.0-nano-Q4_K_M.gguf.bin.gguf", "My-Nano.gguf", "ggml-base.bin", "odd.gguf")) {
            for (bytes in listOf(59_707_625L, 334_728_224L, 1_404_711_296L, 2_352_361_856L)) {
                for (sharp in listOf(true, false).filter { !it || name.endsWith(".gguf") }) assertTrue("$name $bytes $sharp", Recommended.rank(name) <= Recommended.rank(onThePhone(name, bytes, sharp)))
            }
        }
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
        // One that was taken back while it was being listened to keeps its text too, whatever becomes of that hearing.
        dialogues.markFailed(ids[1])
        assertEquals(DialogueState.Ready, dialogues.observe(ids[1]).first()!!.state)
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

    @Test fun whatGaveNoWordsCanBeHeardAgainAndTakenBack() = runTest {
        val id = recording("a")
        assertTrue(dialogues.saveResult(id, ProcessedDialogue("?", emptyList(), emptyList(), "x-nano.gguf", noisy)))
        val never = recording("never")
        dialogues.hearAgain(listOf(id))
        assertEquals("It was listened to once, and says so", DialogueState.Again, dialogues.observe(id).first()!!.state)
        assertEquals("What nobody has listened to yet comes first", listOf(never, id), dialogues.waiting())
        assertFalse(dialogues.hasText(id))
        assertEquals(setOf(id), dialogues.leaveAsTheyAre())
        assertEquals(DialogueState.Ready to noisy, dialogues.observe(id).first()!!.let { it.state to it.heard })
        assertEquals(listOf(never), dialogues.waiting())
    }

    @Test fun whatFailedIsTriedOnceMoreWithAnotherModel() = runTest {
        val (failed, never, silent) = List(3) { recording("$it") }
        val written = recording("written")
        assertTrue(dialogues.saveResult(written, ProcessedDialogue("el", listOf(said(0, 0, 1_000, "κείμενο")), voices(1), "x-nano.gguf")))
        dialogues.markFailed(failed)
        dialogues.markFailed(silent)
        // Its sound is gone: there is nothing to listen to.
        memory.openHelper.writableDatabase.execSQL("UPDATE dialogues SET audio_file = NULL WHERE id = $silent")
        assertEquals(listOf(never), dialogues.waiting())
        assertEquals(setOf(failed), dialogues.retryFailed())
        assertEquals(listOf(failed, never), dialogues.waiting())
        assertEquals(listOf(DialogueState.Failed, DialogueState.Ready), listOf(silent, written).map { dialogues.observe(it).first()!!.state })
        assertTrue(dialogues.retryFailed().isEmpty())
        assertTrue(dialogues.hasText(written) && !dialogues.hasText(failed))
    }

    @Test fun aNewEarTakesOverOnlyWhatItCanWriteBetter() = runTest {
        val (byWhisper, byNano, byLarge, running) = listOf("ggml-base.bin", "x-nano.gguf", "large.gguf", "x-nano.gguf").mapIndexed { i, ear ->
            recording("$i").also { dialogues.saveResult(it, ProcessedDialogue("el", listOf(said(0, 0, 1_000, "κείμενο")), voices(1), ear)) }
        }
        val wordless = recording("wordless")
        memory.openHelper.writableDatabase.execSQL("UPDATE dialogues SET state = ${DialogueEntity.STATE_AGAIN} WHERE id = $wordless")
        val never = recording("never")
        dialogues.hearAgain(listOf(byWhisper, byNano, byLarge, running))
        assertEquals(listOf(never, byWhisper, byNano, byLarge, running, wordless), dialogues.waiting())

        // A small model takes over while the fourth is being listened to. What it could not better keeps its text:
        // the work of another small one, and of the large one. The rest goes on waiting.
        val small = Recommended.rank("y-nano.gguf")
        assertEquals(setOf(byNano, byLarge), dialogues.leaveAsTheyAre(except = running) { Recommended.rank(it.ear) <= small })
        assertEquals(listOf(DialogueState.Ready, DialogueState.Ready), listOf(byNano, byLarge).map { dialogues.observe(it).first()!!.state })
        assertEquals(listOf(never, byWhisper, running, wordless), dialogues.waiting())
        assertEquals(listOf("κείμενο"), dialogues.observeLines(byNano).first().map { it.text })

        // Then Whisper takes over, which betters nobody: only what has no text is left for it.
        assertEquals(setOf(byWhisper, running), dialogues.leaveAsTheyAre(except = null) { Recommended.rank(it.ear) <= Recommended.WHISPER })
        assertEquals(listOf(never, wordless), dialogues.waiting())
        assertTrue(dialogues.leaveAsTheyAre(except = null) { true }.isEmpty())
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

    @Test fun onlyABetterEarLeavesItsNameOnATextItDidNotWrite() = runTest {
        val id = recording("a")
        val timed = noisy.copy(words = 2, voicesMs = 41_000, wordsMs = 193_000)
        assertTrue(dialogues.saveResult(id, ProcessedDialogue("el", listOf(said(0, 0, 1_000, "παλιό κείμενο")), voices(1), "x-nano.gguf", timed)))
        assertEquals("x-nano.gguf" to timed, dialogues.observe(id).first()!!.let { it.ear to it.heard })
        assertEquals("Γράφτηκε με το x-nano σε 3:13 · οι φωνές ξεχωρίστηκαν σε 0:41", workOf(dialogues.observe(id).first()!!))

        // Another small one finds nothing. It hears no better, so nothing is said of it.
        assertFalse(dialogues.saveResult(id, ProcessedDialogue("el", emptyList(), emptyList(), "y-nano.gguf", noisy.copy(wordsMs = 5_000))))
        assertEquals("x-nano.gguf" to timed, dialogues.observe(id).first()!!.let { it.ear to it.heard })

        // The large one finds nothing either. It has listened, and the time of the small one is no longer told as anybody's.
        assertFalse(dialogues.saveResult(id, ProcessedDialogue("el", emptyList(), emptyList(), "large.gguf", noisy.copy(wordsMs = 9_000))))
        val kept = dialogues.observe(id).first()!!
        assertEquals("large.gguf" to timed.copy(voicesMs = 0, wordsMs = 0), kept.ear to kept.heard)
        assertNull("Nobody is named as the writer of a text that another wrote", workOf(kept))
        assertEquals(listOf("παλιό κείμενο"), dialogues.observeLines(id).first().map { it.text })
    }

    @Test fun theLineUnderTheTitleSaysWhoWroteAndHowLongItTook() = runTest {
        val id = recording("a")
        val timed = noisy.copy(words = 2, voicesMs = 41_000, wordsMs = 193_000)
        assertTrue(dialogues.saveResult(id, ProcessedDialogue("el", listOf(said(0, 0, 1_000, "κείμενο")), voices(1), "cohere-transcribe-2.0-Q4_K_M _1_.gguf", timed)))
        val written = dialogues.observe(id).first()!!
        assertEquals("Γράφτηκε με το Cohere Transcribe 2 σε 3:13 · οι φωνές ξεχωρίστηκαν σε 0:41", workOf(written))
        assertEquals("Voices that could not be told apart are not spoken of", "Γράφτηκε με το Cohere Transcribe 2 σε 3:13", workOf(written.copy(heard = timed.copy(voicesMs = 0))))
        // No work takes no time: a short test recording does not read «0:00».
        assertEquals("Γράφτηκε με το Cohere Transcribe 2 σε 0:01 · οι φωνές ξεχωρίστηκαν σε 0:01", workOf(written.copy(heard = timed.copy(voicesMs = 1, wordsMs = 400))))
        assertEquals("Γράφτηκε με το Cohere Transcribe 2 σε 0:02", workOf(written.copy(heard = timed.copy(voicesMs = 0, wordsMs = 1_001))))
        // Nothing is said when nobody took the time, or nobody knows who wrote.
        assertNull(workOf(written.copy(heard = timed.copy(wordsMs = 0))))
        assertNull(workOf(written.copy(heard = null)))
        assertNull(workOf(written.copy(ear = "")))

        // A second one wrote the text, because the first one gave nothing.
        assertNull(standIn(written))
        assertNull(standIn(written.copy(heard = null)))
        assertEquals("Πρώτα την άκουσε το Cohere Transcribe 2 και δεν έγραψε ούτε λέξη", standIn(written.copy(heard = timed.copy(inVain = Recommended.LARGE))))
        assertEquals("Πρώτα την άκουσε το Whisper και δεν έγραψε ούτε λέξη", standIn(written.copy(heard = timed.copy(inVain = Recommended.WHISPER))))

        // Without words: the model that listened is named, when it was given something to listen to.
        assertEquals("Την άκουσε το Cohere Transcribe 2", listenerOf(written.copy(heard = noisy)))
        assertEquals("Την άκουσε το ggml-base", listenerOf(written.copy(ear = "ggml-base.bin", heard = noisy.copy(listenedMs = 42_000))))
        assertNull("Whisper was given nothing", listenerOf(written.copy(ear = "ggml-base.bin", heard = noisy.copy(listenedMs = 0))))
        assertNull(listenerOf(written.copy(ear = "", heard = noisy)))
        assertNull(listenerOf(written.copy(heard = null)))
    }

    @Test fun theTimeOfWorkLeavesOutWaitingAndStandingStill() {
        var wall = 0L
        var busy = 0L
        fun clock() = WorkClock({ wall }, { busy })
        fun pass(ms: Long, processors: Double) {
            wall += ms
            busy += (ms * processors).toLong()
        }

        // Four processors work, and somebody holds the work up for half a minute to get an answer.
        val held = clock()
        pass(30_000, 4.0)
        held.pause()
        pass(30_000, 3.0)
        held.resume()
        pass(12_000, 4.0)
        held.pause()
        assertEquals(42_000, held.ms)

        // 45 minutes of work, and in the middle of it the phone lets the app stand still for four hours: nobody can say how long the work took.
        val frozen = clock()
        repeat(6) {
            pass(300_000, 4.0)
            frozen.pause()
            frozen.resume()
        }
        pass(4 * 3_600_000L + 300_000, 0.08)
        frozen.pause()
        frozen.resume()
        repeat(2) {
            pass(300_000, 4.0)
            frozen.pause()
            frozen.resume()
        }
        assertEquals(0, frozen.ms)

        // A long stretch counts as work when the processors did at least half of what one of them can do.
        val slow = clock()
        pass(25_000, 0.52)
        slow.pause()
        assertEquals(25_000, slow.ms)
        val idle = clock()
        pass(25_000, 0.48)
        idle.pause()
        assertEquals(0, idle.ms)
        // Short work is believed, whatever the coarse clock of the processors says, and it is never nothing.
        val quick = clock()
        pass(300, 0.0)
        quick.pause()
        assertEquals(300, quick.ms)
        val none = clock()
        none.pause()
        assertEquals(1, none.ms)
    }

    @Test fun thePhoneRemembersWhatItFoundOutAboutEachModel() = runTest {
        val notes = EarNotes(context)
        fun heard(givenMs: Long, wordsMs: Long, twice: Boolean = false) = noisy.copy(totalMs = 900_000, listenedMs = givenMs, words = 1, twice = twice, wordsMs = wordsMs)
        suspend fun paces() = notes.all.first().mapValues { it.value.pace }
        assertTrue(notes.all.first().isEmpty())
        notes.heard("nano.gguf", heard(600_000, 60_000))
        notes.heard("nano.gguf", heard(300_000, 60_000))
        notes.heard("large.gguf", heard(600_000, 200_000))
        // What says nothing about the model is left out: a time that could not be trusted, a second pass,
        // a model that was given next to nothing, a hearing that told nothing, and nobody's work.
        notes.heard("large.gguf", heard(600_000, 0))
        notes.heard("large.gguf", heard(600_000, 900_000, twice = true))
        notes.heard("large.gguf", heard(9_000, 60_000))
        notes.heard("large.gguf", null)
        notes.heard("", heard(600_000, 60_000))
        // Of an hour in which hardly anybody speaks, most of the time goes into looking for voices.
        notes.heard("large.gguf", noisy.copy(totalMs = 3_600_000, listenedMs = 62_000, words = 1, wordsMs = 66_000))
        // Seconds of work for a minute of what the model was given, over all of it and not as a mean of means.
        assertEquals(mapOf("nano.gguf" to 8, "large.gguf" to 20), paces())
        notes.heard("quick.gguf", heard(600_000, 2_000))
        assertEquals(1, paces()["quick.gguf"])

        // What came of a trial stands next to it, also for a model that has heard nothing else yet. The last one counts.
        notes.tried("large.gguf", Trial(12, 30))
        notes.tried("large.gguf", Trial(38, 40))
        notes.tried("new.gguf", Trial(end = Trial.End.Unreadable))
        assertEquals(20 to Trial(38, 40), notes.of("large.gguf").let { it.pace to it.trial })
        assertEquals(null to Trial(end = Trial.End.Unreadable), notes.of("new.gguf").let { it.pace to it.trial })
        assertEquals(null to null, notes.of("never-there.gguf").let { it.pace to it.trial })

        // It goes with the file, and with nothing else. A file of the same size that comes under the name is as fast, but has yet to be tried.
        notes.forget("nano.gguf")
        notes.forget("never-there.gguf")
        notes.forget("large.gguf", pace = false)
        assertEquals(setOf("large.gguf", "quick.gguf", "new.gguf"), notes.all.first().keys)
        assertEquals(20 to null, notes.of("large.gguf").let { it.pace to it.trial })

        val said = listOf(1 to "1 δευτερόλεπτο", 8 to "8 δευτερόλεπτα", 60 to "1 λεπτό", 75 to "1:15 λεπτά", 120 to "2 λεπτά", 4_320 to "1 ώρα και 12 λεπτά")
        for ((seconds, words) in said) assertEquals("Εδώ θέλει $words για κάθε λεπτό που ακούει", paceInWords(seconds).replace('\u00A0', ' '))
    }

    @Test fun whatIsKnownOfAModelComesAndGoesWithItsFile() = runTest {
        val notes = EarNotes(context)
        val store = ModelStore(context, AppFiles(context), AppSettings(context), notes)
        val whisper = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putInt(0x67676d6c).putInt(51_866).array()
        suspend fun bring(name: String, content: ByteArray) = store.add(Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(content) }), null) {}.model

        for (name in listOf("a.bin", "b.bin", "c.bin")) bring(name, whisper)
        assertEquals("greek-nano.gguf", bring("greek.gguf", cohere()).name)
        val last = bring("d.bin", whisper)
        for (name in listOf("d.bin", "greek-nano.gguf")) notes.heard(name, noisy.copy(wordsMs = 60_000))
        notes.tried("greek-nano.gguf", Trial(36, 39))
        // With the file goes what was found out about it, and the best ear that is left takes over.
        store.delete(last)
        assertEquals("greek-nano.gguf", store.active(ModelKind.Speech)?.name)
        assertEquals(setOf("greek-nano.gguf"), notes.all.first().keys)
        // A file of the same size is as fast. Whether it works, it has to show anew: the one before may have been damaged.
        bring("greek.gguf", cohere())
        assertEquals(5 to null, notes.of("greek-nano.gguf").let { it.pace to it.trial })
        bring("greek.gguf", cohere("general.name" to "another"))
        assertTrue(notes.all.first().isEmpty())
    }

    @Test fun whoListensAlongIsRememberedUntilItsFileGoes() = runTest {
        val settings = AppSettings(context)
        val store = ModelStore(context, AppFiles(context), settings, EarNotes(context))
        val whisper = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putInt(0x67676d6c).putInt(51_866).array()
        suspend fun bring(name: String) = store.add(Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(whisper) }), null) {}.model

        val one = bring("one.bin")
        for (name in listOf(one.name, bring("two.bin").name, bring("three.bin").name)) settings.setCouncil(name, true)
        settings.setCouncil("three.bin", false)
        assertEquals(setOf("one.bin", "two.bin"), settings.current().council)
        store.delete(one)
        assertEquals(setOf("two.bin"), settings.current().council)
        assertTrue(settings.current().judges)
        settings.setJudge(false)
        assertFalse(settings.current().judges)
    }

    @Test fun whatDoesNotWorkHereComesIntoUseOnlyWhenNothingElseIsLeft() = runTest {
        val notes = EarNotes(context)
        val store = ModelStore(context, AppFiles(context), AppSettings(context), notes)
        val whisper = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).putInt(0x67676d6c).putInt(51_866).array()
        suspend fun bring(name: String, content: ByteArray) = store.add(Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(content) }), null) {}.model

        val old = bring("a.bin", whisper)
        bring("greek.gguf", cohere())
        val last = bring("b.bin", whisper)
        notes.tried("greek-nano.gguf", Trial(0, 0))
        // By what they hear, the small Cohere would be next. This phone has found out that it writes nothing here.
        store.delete(last)
        assertEquals("a.bin", store.active(ModelKind.Speech)?.name)
        store.delete(old)
        assertEquals("One that may not work is better than none", "greek-nano.gguf", store.active(ModelKind.Speech)?.name)
    }

    @Test fun aTextSpeaksForTheModelThatWroteIt() = runTest {
        suspend fun written(ear: String, heard: Heard?) = recording("$ear ${heard?.wordsMs}").also {
            assertTrue(dialogues.saveResult(it, ProcessedDialogue("el", listOf(said(0, 0, 1_000, "κείμενο")), voices(1), ear, heard)))
        }
        val timed = noisy.copy(words = 1, wordsMs = 193_000)
        assertFalse(dialogues.hasTextBy("x-nano.gguf"))
        val id = written("x-nano.gguf", timed)
        assertTrue(dialogues.hasTextBy("x-nano.gguf"))
        assertFalse(dialogues.hasTextBy("large.gguf"))

        // A better one listens to it later and finds nothing. Its name is on the text from then on, but the text is not its work.
        dialogues.hearAgain(listOf(id))
        assertFalse(dialogues.saveResult(id, ProcessedDialogue("el", emptyList(), emptyList(), "large.gguf", noisy.copy(wordsMs = 9_000))))
        assertEquals("large.gguf", dialogues.observe(id).first()!!.ear)
        assertFalse(dialogues.hasTextBy("large.gguf"))
        // Neither is a conversation in which it found no words.
        assertTrue(dialogues.saveResult(recording("silent"), ProcessedDialogue("el", emptyList(), emptyList(), "large.gguf", noisy.copy(wordsMs = 9_000))))
        assertFalse(dialogues.hasTextBy("large.gguf"))

        // Older versions of the app did not say how long the writing took, or said nothing about the hearing at all. Their texts are believed.
        for ((ear, heard) in listOf("old-nano.gguf" to noisy.encoded().split(' ').take(13).joinToString(" "), "ggml-base.bin" to "")) {
            val old = written(ear, null)
            memory.openHelper.writableDatabase.execSQL("UPDATE dialogues SET heard = ? WHERE id = ?", arrayOf<Any?>(heard, old))
            assertTrue(ear, dialogues.hasTextBy(ear))
        }
        assertTrue(Heard.wroteIt(timed.encoded()) && !Heard.wroteIt(timed.copy(wordsMs = 0).encoded()))
        assertFalse("What a later version of the app means by its numbers is not known", Heard.wroteIt(timed.encoded().replaceFirst("1 ", "2 ")))
    }

    @Test fun whatAWorseEarWroteIsOfferedToTheOneInUse() = runTest {
        suspend fun written(ear: String, language: String = "el"): Dialogue {
            val id = recording("$ear $language")
            assertTrue(dialogues.saveResult(id, ProcessedDialogue(language, listOf(said(0, 0, 1_000, "κάτι")), voices(1), ear)))
            return dialogues.observe(id).first()!!
        }
        val small = listOf(written("nano.gguf"), written("nano.gguf", "en"))
        val large = written("large.gguf")
        val old = written("ggml-base.bin")
        val all = small + large + old
        val models = listOf(onThePhone("large.gguf", 1_404_711_296), onThePhone("nano.gguf", 334_728_224), onThePhone("ggml-base.bin", 59_707_625))
        fun using(name: String?, language: String = "el", among: List<Dialogue> = all, notes: Map<String, EarNote> = emptyMap()) =
            writtenWorse(among, models.map { it.copy(active = it.name == name) }, language, notes)
        assertEquals((small + old).map { it.id }, using("large.gguf"))
        assertEquals(listOf(old.id), using("nano.gguf"))
        assertTrue(using("ggml-base.bin").isEmpty() && using(null).isEmpty())
        // One that does not work on this phone would write nothing better, whatever went wrong: under it stands what to do.
        for (failed in listOf(Trial(0, 7), Trial(end = Trial.End.Broken), Trial(end = Trial.End.Fatal), Trial(end = Trial.End.Slow))) {
            assertTrue("$failed", using("large.gguf", notes = mapOf("large.gguf" to EarNote(trial = failed))).isEmpty())
        }
        val others = mapOf("large.gguf" to EarNote(trial = Trial(38, 40)), "nano.gguf" to EarNote(trial = Trial(end = Trial.End.Fatal)))
        assertEquals("What is noted about another one changes nothing", (small + old).map { it.id }, using("large.gguf", notes = others))
        // A file that is no longer on the phone is judged by its name.
        assertEquals((small + old).map { it.id }, writtenWorse(all, listOf(onThePhone("large.gguf", 1_404_711_296, active = true)), "el", emptyMap()))
        // What is waiting, is being listened to again, has failed or has no sound left is not offered.
        val busy = listOf(old.copy(state = DialogueState.Waiting), old.copy(state = DialogueState.Again), old.copy(state = DialogueState.Failed), old.copy(audioFile = null))
        assertTrue(using("large.gguf", among = busy).isEmpty())
        // One that hears as well as the one in use has listened to it before the weaker one, and gave nothing: it would again.
        fun inVain(rank: Int) = listOf(old.copy(heard = noisy.copy(words = 3, inVain = rank)))
        assertEquals(listOf(listOf(old.id), emptyList(), listOf(old.id), listOf(old.id)), listOf(0, Recommended.LARGE, Recommended.NANO, Recommended.WHISPER).map { using("large.gguf", among = inVain(it)) })
        assertEquals(listOf(listOf(old.id), emptyList(), emptyList(), listOf(old.id)), listOf(0, Recommended.LARGE, Recommended.NANO, Recommended.WHISPER).map { using("nano.gguf", among = inVain(it)) })
        // A mind in use is no ear.
        assertTrue(writtenWorse(all, models + ModelFile(ModelKind.Chat, File("gemma-3-1b-it-qat-Q4_0.gguf"), true), "el", emptyMap()).isEmpty())

        // The better ears for Greek do not know every language. Where one of the others is spoken, nothing is offered to them,
        assertTrue(using("large.gguf", "sq").isEmpty() && using("nano.gguf", "tr").isEmpty())
        // and a conversation in which such a language was heard is left with Whisper's text; one without a language has no text to lose.
        val albanian = written("ggml-base.bin", "sq")
        val unknown = written("ggml-base.bin", "?")
        val unheard = written("ggml-base.bin", "")
        for (language in listOf("", "el")) assertEquals(language, listOf(old.id, unknown.id, unheard.id), using("nano.gguf", language, all + albanian + unknown + unheard))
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
        // How long the work took stands behind them, and what the version before wrote is still read.
        val timed = heard.copy(voicesMs = 41_000, wordsMs = 193_000)
        assertEquals(timed, Heard.decode(timed.encoded()))
        assertEquals(heard, Heard.decode(timed.encoded().split(' ').take(13).joinToString(" ")))
        assertEquals(heard.copy(voicesMs = 41_000), Heard.decode(timed.encoded().split(' ').take(14).joinToString(" ")))
        assertEquals("Nonsense is nobody's time", heard, Heard.decode(timed.encoded().split(' ').take(13).joinToString(" ") + " -5 -1 -2"))
        val second = timed.copy(inVain = Recommended.NANO)
        assertEquals(second, Heard.decode(second.encoded()))
        assertEquals(timed, Heard.decode(second.encoded().split(' ').take(15).joinToString(" ")))
        // Three seconds of a voice, if only with help, are worth a second listener.
        assertEquals(listOf(false, true), listOf(2_999L, 3_000L).map { noisy.copy(voiceMs = it).voiced })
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
            assertTrue(broken.body, "9:10 από τα 12:56" in broken.body && "δοκίμασε άλλο μοντέλο" in broken.body && "«Δοκιμή»" in broken.body)
        }

        // Somebody deleted every line: words were written, and none is left.
        assertEquals("Δεν έχει μείνει κείμενο", NoWords.about(noisy.copy(words = 12), true).title)
        // Also when nearly all of the recording is a microphone that was shut off.
        assertEquals("Δεν έχει μείνει κείμενο", NoWords.about(mute.copy(totalMs = 1_800_000, silentMs = 1_780_000, listenedMs = 20_000, words = 14), true).title)
        // An older version listened, and did not say what it did.
        assertNull(NoWords.about(null, true).detail)
        assertTrue(NoWords.about(noisy.copy(wordsMs = 193_000), true).detail!!.endsWith("στάθμη -39 dB · χρόνος ακρόασης 3:13"))
        assertTrue("A look of less than a second took some time", NoWords.about(noisy.copy(wordsMs = 400), true).detail!!.endsWith("χρόνος ακρόασης 0:01"))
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

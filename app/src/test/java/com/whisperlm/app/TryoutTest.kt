package com.whisperlm.app

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.net.Uri
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.Complaint
import com.whisperlm.app.core.CrashGuard
import com.whisperlm.app.core.Journal
import com.whisperlm.app.core.Wakefulness
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.domain.Trial
import com.whisperlm.app.domain.Trial.End
import com.whisperlm.app.ml.NativeRuntime
import com.whisperlm.app.ml.gpu.GpuProbe
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.models.Fingerprint
import com.whisperlm.app.ml.models.Marks
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelImporter
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.whisper.DeadModelException
import com.whisperlm.app.ml.whisper.Transcript
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.WhisperEngine
import com.whisperlm.app.ml.whisper.Word
import com.whisperlm.app.processing.KeepAlive
import com.whisperlm.app.processing.Tryout
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder

/**
 * What becomes of a hearing model whose trial goes wrong. The C++ library is not there in a test, so no model can
 * listen, and every trial that takes place ends as broken: that is all these tests need.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class TryoutTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val files = AppFiles(context)
    private val settings = AppSettings(context)
    private val notes = EarNotes(context)
    private val store = ModelStore(context, files, settings, notes)
    private val awake = Wakefulness(context)
    private val keepAlive = KeepAlive(context, awake)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val broken = Trial(end = End.Broken)

    @After fun stop() = scope.cancel()

    /** Every start of the app has a new one. */
    private fun tryout(): Tryout {
        val runtime = NativeRuntime(context, files)
        val guard = CrashGuard(context)
        val llm = LlmEngine(context, runtime, store, files, settings, GpuProbe(context), keepAlive, guard, awake, Journal(context))
        return Tryout(context, scope, WhisperEngine(runtime, store, files, notes), llm, store, settings, notes, files, keepAlive, guard, runtime)
    }

    private fun importer() = ModelImporter(context, store, keepAlive, CrashGuard(context), Journal(context), scope)

    /** A Whisper model of this [name] whose copy into the app does not end before somebody says so. */
    private fun slowly(name: String, until: CountDownLatch): Uri {
        val uri = Uri.parse("content://chosen.test/$name")
        val whisper = ByteBuffer.allocate(20_000).order(ByteOrder.LITTLE_ENDIAN).putInt(0x67676d6c).putInt(51_866).array()
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            object : ByteArrayInputStream(whisper) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    // The beginning tells what kind of file it is. The copy goes on from there.
                    if (pos >= 8_192) until.await()
                    return super.read(b, off, len)
                }
            }
        }
        return uri
    }

    /** Whisper models that hear equally well, each a little larger than the one before. The one that comes last is in use, as every file is that has just come. */
    private suspend fun bring(vararg names: String) {
        for ((i, name) in names.withIndex()) {
            val whisper = ByteBuffer.allocate(64 * (i + 1)).order(ByteOrder.LITTLE_ENDIAN).putInt(0x67676d6c).putInt(51_866).array()
            store.add(Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(whisper) }), null) {}
        }
    }

    private suspend fun ear(name: String): ModelFile = store.models.first().first { it.kind == ModelKind.Speech && it.name == name }

    private suspend fun inUse() = store.active(ModelKind.Speech)?.name

    private fun appEnds(reason: Int, importance: Int) {
        val info = ApplicationExitInfoBuilder.newBuilder().setProcessName(context.packageName).setReason(reason).setImportance(importance).setTimestamp(System.currentTimeMillis()).build()
        shadowOf(context.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(info)
    }

    private fun onScreen(yes: Boolean) {
        val own = ActivityManager.RunningAppProcessInfo(context.packageName, Process.myPid(), arrayOf(context.packageName))
        own.importance = if (yes) ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND else ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
        shadowOf(context.getSystemService(ActivityManager::class.java)).setProcesses(listOf(own))
    }

    @Test fun whoeverFailsItsTrialGivesWayToTheNextOneThatMayWork() = runBlocking {
        bring("a.bin", "b.bin", "c.bin")
        val tryout = tryout()
        assertEquals("c.bin", inUse())
        assertEquals(broken, tryout.of(ear("c.bin")))
        assertEquals("The next recording would have been given to it", broken to "a.bin", notes.of("c.bin").trial to inUse())
        assertNull(tryout.running.value)

        // Somebody chooses it again. One that is not in use changes nothing by failing.
        store.activate(ModelKind.Speech, "c.bin")
        assertEquals(broken, tryout.of(ear("b.bin")))
        assertEquals(broken to "c.bin", notes.of("b.bin").trial to inUse())
        // It fails once more, and the only one that is left gets its turn. When that one fails as well, it stays: better than none.
        tryout.of(ear("c.bin"))
        assertEquals("a.bin", inUse())
        assertEquals(broken, tryout.of(ear("a.bin")))
        assertEquals(broken to "a.bin", notes.of("a.bin").trial to inUse())
    }

    @Test fun whoOnlyNeedsToKnowDoesNotTryWhatIsKnown() = runBlocking {
        bring("a.bin", "b.bin")
        val tryout = tryout()
        notes.tried("b.bin", Trial(31, 40))
        assertEquals("A trial that was passed is believed", Trial(31, 40), tryout.of(ear("b.bin"), again = false))
        notes.tried("b.bin", Trial(end = End.Fatal))
        assertEquals("One that has brought the app down is tried only when somebody asks for it", Trial(end = End.Fatal), tryout.of(ear("b.bin"), again = false))
        assertEquals(Trial(end = End.Fatal) to "b.bin", notes.of("b.bin").trial to inUse())
        // One that failed may work by now, and one that nobody has tried is not known at all.
        notes.tried("b.bin", Trial(end = End.Unreadable))
        assertTrue(!tryout.justFailed(ear("b.bin")))
        assertEquals(broken, tryout.of(ear("b.bin"), again = false))
        assertEquals(broken to "a.bin", notes.of("b.bin").trial to inUse())
        assertEquals(broken, tryout.of(ear("a.bin"), again = false))
        // One that failed a moment ago would only fail once more, before every conversation that waits: the note is believed.
        notes.tried("b.bin", Trial(end = End.Unreadable))
        assertTrue(tryout.justFailed(ear("b.bin")))
        assertEquals("No new trial has taken place", Trial(end = End.Unreadable), tryout.of(ear("b.bin"), again = false))
        // Until somebody chooses it again, or a new round of conversations begins. The other one is still believed to have failed.
        tryout.afresh(ear("b.bin"))
        assertTrue(!tryout.justFailed(ear("b.bin")) && tryout.justFailed(ear("a.bin")))
        assertEquals(broken, tryout.of(ear("b.bin"), again = false))
        tryout.afresh()
        assertTrue(!tryout.justFailed(ear("a.bin")) && !tryout.justFailed(ear("b.bin")))
        // And a file that comes under its name is another model.
        tryout.of(ear("a.bin"))
        assertTrue(tryout.justFailed(ear("a.bin")))
        delay(20)
        bring("a.bin")
        assertTrue(!tryout.justFailed(ear("a.bin")))

        // A file that somebody deleted meanwhile takes no note with it: one that comes under its name may be another.
        notes.forget("a.bin")
        val gone = ear("a.bin")
        gone.file.delete()
        tryout.of(gone)
        assertNull(notes.of("a.bin").trial)
    }

    @Test fun whoeverIsNotDoneInTimeIsTooSlowForThisPhone() = runBlocking {
        bring("a.bin", "b.bin")
        val tryout = tryout()
        val slow = Trial(end = End.Slow)
        // No time at all: nobody is done in that.
        tryout.limitMs = 0
        assertEquals(slow, tryout.of(ear("b.bin")))
        assertEquals("It gives way like any other that does not work here", slow to "a.bin", notes.of("b.bin").trial to inUse())
        assertNull(tryout.running.value)
        // Minutes are not spent on it a second time unasked: whoever only needs to know believes the note.
        tryout.limitMs = Tryout.LIMIT_MS
        assertEquals(slow, tryout.of(ear("b.bin"), again = false))
        // Whoever asks gets a new trial. Here nothing can listen, and that is found out at once.
        assertEquals(broken, tryout.of(ear("b.bin")))
        assertEquals(broken, notes.of("b.bin").trial)
    }

    @Test fun aTrialThatEndedTheAppIsKnownTheNextTime() = runBlocking {
        bring("a.bin", "b.bin")
        // Android took the app away while nobody looked at it. That says nothing about the model.
        CrashGuard(context).begin(CrashGuard.Work.Trying, "b.bin")
        appEnds(ApplicationExitInfo.REASON_LOW_MEMORY, ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
        tryout().settled()
        assertEquals(null to "b.bin", notes.of("b.bin").trial to inUse())

        // It ended with the trial before somebody's eyes: the model was too much, and the next recording goes to a smaller one.
        CrashGuard(context).begin(CrashGuard.Work.Trying, "b.bin")
        appEnds(ApplicationExitInfo.REASON_LOW_MEMORY, ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE)
        tryout().settled()
        assertEquals(Trial(end = End.Fatal) to "a.bin", notes.of("b.bin").trial to inUse())
        tryout().settled()
        assertEquals("It is told once", "a.bin", inUse())

        // A file that is gone by then is noted all the same: a note about nobody holds nobody back.
        CrashGuard(context).begin(CrashGuard.Work.Trying, "gone.bin")
        appEnds(ApplicationExitInfo.REASON_CRASH_NATIVE, ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
        tryout().settled()
        assertEquals(Trial(end = End.Fatal) to "a.bin", notes.of("gone.bin").trial to inUse())
    }

    @Test fun aModelThatHasJustComeIsTriedBeforeSomebodysEyes() = runBlocking {
        bring("a.bin", "b.bin")
        val tryout = tryout()
        val model = ear("b.bin")
        // Somebody went to fetch the next one while this one was copied.
        onScreen(false)
        assertTrue(!keepAlive.inFront)
        val welcome = scope.launch { tryout.welcome(model) }
        delay(4_500)
        assertTrue("Not behind somebody's back: there it would crawl, and stand still when Android likes", welcome.isActive && notes.of("b.bin").trial == null)
        onScreen(true)
        withTimeout(30_000) { welcome.join() }
        assertEquals(broken to "a.bin", notes.of("b.bin").trial to inUse())

        // What a conversation has found out in the meantime is not asked once more.
        store.activate(ModelKind.Speech, "b.bin")
        tryout.welcome(model)
        assertEquals("b.bin", inUse())
    }

    @Test fun whoLeftWhileAnotherFileWasCopiedIsWaitedForOnceMore() = runBlocking {
        bring("a.bin", "b.bin")
        val importer = importer()
        val tryout = tryout()
        val model = ear("b.bin")
        onScreen(true)
        // The next file is on its way while this one is welcomed. A trial next to the copy would say little about its pace.
        val copied = CountDownLatch(1)
        importer.add(listOf(slowly("c.bin", copied)))
        withTimeout(10_000) { importer.state.first { it?.copying == true } }
        val welcome = scope.launch { tryout.welcome(model) }
        delay(3_000)
        assertTrue(welcome.isActive && notes.of("b.bin").trial == null)
        // Somebody goes to fetch one more, and then the copy ends.
        onScreen(false)
        copied.countDown()
        withTimeout(10_000) { importer.state.first { it?.copying == false } }
        assertEquals(true, importer.state.value?.arrived)
        delay(1_000)
        assertTrue("Not behind somebody's back, however long the trial has waited", welcome.isActive && notes.of("b.bin").trial == null)
        onScreen(true)
        withTimeout(30_000) { welcome.join() }
        assertEquals(broken, notes.of("b.bin").trial)
    }

    @Test fun nobodyIsDisturbedInARecording() = runBlocking {
        bring("a.bin", "b.bin")
        val tryout = tryout()
        val model = ear("b.bin")
        onScreen(true)
        val recording = awake.hold("recording")
        val welcome = scope.launch { tryout.welcome(model) }
        delay(3_000)
        assertTrue(welcome.isActive && notes.of("b.bin").trial == null)
        recording.close()
        withTimeout(30_000) { welcome.join() }
        assertEquals(broken, notes.of("b.bin").trial)
    }

    /** The first bytes of a Cohere Transcribe, which can listen in two ways. */
    private suspend fun bringSharp(name: String): ModelFile {
        val out = java.io.ByteArrayOutputStream()
        fun number(n: Int, bytes: Int = 8) = repeat(bytes) { out.write(if (it < 4) n shr (8 * it) else 0) }
        fun text(s: String) { number(s.length); out.write(s.toByteArray()) }
        out.write("GGUF".toByteArray())
        number(3, 4)
        number(0)
        number(2)
        for ((key, value) in listOf("general.architecture" to "cohere_v2", "stt.cohere_v2.variant" to "x")) { text(key); number(8, 4); text(value) }
        out.write(ByteArray(64))
        return store.add(Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(out.toByteArray()) }), null) {}.model.also { assertTrue(it.sharp) }
    }

    private fun wrote(text: String) = Transcript("el", listOf(TranscriptSegment(0, 20_000, listOf(Word(0, 20_000, text, 1f, false)), 0f, 1f)), emptyList(), "")

    /** A phone on which the usual way of a sharp model does [usual] and the light one [light]. Tells which ways were gone. */
    private fun Tryout.where(usual: () -> Transcript, light: () -> Transcript = { wrote(Trial.TEXT) }): List<Boolean> {
        val gone = ArrayList<Boolean>()
        ear = { _, _, lightly, _ -> gone += lightly; if (lightly) light() else usual() }
        return gone
    }

    @Test fun whatDoesNotWorkInOneWayIsTriedInTheOther() = runBlocking {
        val model = bringSharp("greek-nano.gguf")
        val tryout = tryout()
        // It works, and nobody asks for more.
        var ways = tryout.where({ wrote(Trial.TEXT) })
        assertEquals(Trial(39, 39), tryout.of(model))
        assertEquals(listOf(false), ways)

        // Nonsense, a damaged computation, and a file that cannot be opened: the light way comes at once, and is the one from then on.
        for (usual in listOf({ wrote("άλλα λόγια") }, { throw DeadModelException("x", End.Broken, "numbers: none") }, { throw DeadModelException("x", End.Unreadable, "unreadable: x") }, { throw Complaint("x", "memory: no room") })) {
            notes.forget(model.name)
            ways = tryout.where(usual)
            assertEquals(Trial(39, 39, light = true), tryout.of(model))
            assertEquals(listOf(false, true), ways)
            assertTrue(notes.of(model.name).trial!!.goesLight(sharp = true))
            // What went wrong in the usual way stays to be seen, although it works now.
            assertEquals(listOf("✗", "·"), notes.of(model.name).log.map { it.take(1) })
            assertEquals("It is not asked for the usual way again", listOf(false, true, true), tryout.of(model).let { ways })
            assertTrue(notes.of(model.name).run { log.size == 3 && troubled })
        }
        // One that is written for another program is so in every way.
        notes.forget(model.name)
        ways = tryout.where({ throw DeadModelException("x", End.Foreign, "foreign: x") })
        assertEquals(Trial(end = End.Foreign) to listOf(false), tryout.of(model) to ways)

        // Neither works. What each of them did stands in the details, for whoever is to find out why.
        notes.forget(model.name)
        // The first is noted before the other begins: that may bring the app down.
        var between: Trial? = null
        ways = tryout.where({ throw DeadModelException("x", End.Broken, "numbers: what was heard are none, at 1 s") }, { between = runBlocking { notes.of(model.name).trial }; wrote("ένα δύο") })
        val failed = tryout.of(model)
        assertEquals(Trial(0, 2, light = true) to broken, failed to between)
        assertTrue(failed.failed(sharp = true) && !failed.mayYetWork(sharp = true))
        val details = notes.of(model.name).details!!
        assertTrue(details, listOf("Μνήμη ", "greek-nano.gguf, ", "άγνωστο αρχείο", "Συνηθισμένος τρόπος: Broken", "numbers: what was heard are none, at 1 s", "Ελαφρύς τρόπος: Done", "«ένα δύο»").all { it in details })
        assertEquals("Whoever asks once more gets both", listOf(false, true, false, true), tryout.of(model).let { ways })
        repeat(4) { tryout.of(model) }
        assertEquals("Only the last lines are kept", 10, notes.of(model.name).log.size)

        // Minutes are not spent twice in a row.
        notes.forget(model.name)
        ways = tryout.where({ error("Nobody gets that far") })
        tryout.limitMs = 0
        assertEquals(Trial(end = End.Slow), tryout.of(model))
        tryout.limitMs = Tryout.LIMIT_MS
        assertTrue(notes.of(model.name).trial!!.mayYetWork(sharp = true))
        assertEquals("The next one goes the light way", Trial(39, 39, light = true), tryout.of(model))
        assertEquals(listOf(true), ways)
        assertNull("With a model that works there is nothing to find out", tryout.running.value)
    }

    @Test fun aDamagedFileIsSaidToBeOne() = runBlocking {
        val model = bringSharp("greek-nano.gguf")
        val bytes = model.file.readBytes()
        // Two pieces are enough, the second of them far away: the file only needs its length.
        val whole = bytes + ByteArray(Fingerprint.PIECE)
        store.prints = listOf(Fingerprint(model.name, whole.size.toLong(), Marks().apply { add(whole, whole.size) }.all().toLongArray()))
        model.file.writeBytes(whole.copyOf().also { it[whole.size - 9] = 1 })
        val tryout = tryout()
        val ways = tryout.where({ wrote("άλλα λόγια") })
        assertEquals("The other way would read the same wrong numbers", Trial(0, 2, pieces = 2, hurt = 1), tryout.of(model))
        assertEquals(listOf(false), ways)
        assertTrue(notes.of(model.name).details!!.contains("λάθος 1 από 2 κομμάτια: 1"))
        // The same file, and now it is right.
        model.file.writeBytes(whole)
        assertEquals(Trial(39, 39, light = true, pieces = 2), tryout.of(model))
        assertTrue(notes.of(model.name).details!!.contains("και τα 2 κομμάτια σωστά"))
    }

    @Test fun aNewVersionOfTheAppTriesOnceMoreWhatTheOldOneFailed() = runBlocking {
        val model = bringSharp("greek-nano.gguf")
        onScreen(true)
        // As version 2.4 has noted it.
        for (old in listOf("3 9 Done", "0 0 Unreadable", "0 0 Broken", "0 0 Fatal")) {
            notes.tried(model.name, Trial.decode(old)!!)
            val tryout = tryout()
            val ways = tryout.where({ wrote("άλλα λόγια") })
            withTimeout(30_000) { tryout.secondChances() }
            assertEquals(old, Trial(39, 39, light = true) to (if ("Fatal" in old) listOf(true) else listOf(false, true)), notes.of(model.name).trial to ways)
            // What works, and what has failed in both ways, is left alone.
            val next = tryout()
            val none = next.where({ error("Nobody asks") }, { error("Nobody asks") })
            next.secondChances()
            notes.tried(model.name, Trial(3, 9, light = true))
            next.secondChances()
            assertTrue(none.isEmpty())
        }
    }

    @Test fun whatWorksAfterAllComesBackIntoUse() = runBlocking {
        bring("a.bin")
        val model = bringSharp("greek-nano.gguf")
        onScreen(true)
        val tryout = tryout()
        val back = ArrayList<Pair<String, Boolean>>()
        val watcher = scope.launch(start = CoroutineStart.UNDISPATCHED) { tryout.recovered.collect { back += it.name to it.active } }
        suspend fun works() = tryout.where({ wrote(Trial.TEXT) }).also { withTimeout(30_000) { tryout.start(model)!!.join() } }
        suspend fun fails() = tryout.where({ wrote("άλλα λόγια") }, { wrote("άλλα λόγια") }).also { tryout.of(model) }

        // Version 2.4 has taken it out of use, and did not say so. It is the better one of the two.
        notes.tried(model.name, Trial.decode("0 0 Broken")!!)
        settings.setWhisperModel("a.bin")
        tryout.where({ wrote("άλλα λόγια") })
        withTimeout(30_000) { tryout.secondChances() }
        // It is told on another thread.
        withTimeout(5_000) { while (back.isEmpty()) delay(20) }
        assertEquals(model.name to listOf(model.name to true), inUse() to back)

        // This version knows for whom the other one stands in.
        fails()
        assertEquals("a.bin" to model.name, inUse() to settings.current().displaced)
        works()
        assertEquals(model.name to null, inUse() to settings.current().displaced)
        works()
        assertEquals("One that worked before has not come back from anywhere", 2, back.size)

        // Somebody has chosen another one since. That stays, and what works now can be chosen.
        fails()
        store.activate(ModelKind.Speech, "a.bin")
        works()
        assertEquals("a.bin" to (model.name to false), inUse() to back.last())

        // One that writes the words although its file is damaged does not come into use by itself.
        val whole = model.file.readBytes() + ByteArray(Fingerprint.PIECE)
        store.prints = listOf(Fingerprint(model.name, whole.size.toLong(), Marks().apply { add(whole, whole.size) }.all().toLongArray()))
        model.file.writeBytes(whole.copyOf().also { it[whole.size - 9] = 1 })
        store.activate(ModelKind.Speech, model.name)
        fails()
        val before = back.size
        works()
        assertEquals("a.bin" to before, inUse() to back.size)
        assertEquals(Trial(39, 39, pieces = 2, hurt = 1), notes.of(model.name).trial)
        watcher.cancel()
    }

    @Test fun whoWaitsForAConversationIsNotTimed() = runBlocking {
        val model = bringSharp("greek-nano.gguf")
        val tryout = tryout()
        tryout.where({ wrote(Trial.TEXT) })
        tryout.limitMs = 1_000
        val over = CompletableDeferred<Unit>()
        scope.launch(start = CoroutineStart.UNDISPATCHED) { tryout.alone { over.await() } }
        val trial = scope.async { tryout.of(model) }
        delay(2_000)
        assertTrue("Nor would the end of the app be laid to it", trial.isActive && !File(context.noBackupFilesDir, "begun-trying").exists())
        over.complete(Unit)
        assertEquals(Trial(39, 39), withTimeout(30_000) { trial.await() })
    }

    @Test fun whatBreaksOffInAConversationGoesOnInItsOtherWay() = runBlocking {
        val model = bringSharp("greek-nano.gguf")
        val tryout = tryout()
        for (reason in listOf("numbers: what was heard are none, at 754 s", "memory: no room to listen, at 0 s", "compute: listening broke off, at 3 s")) {
            // It has passed its trial, or nobody has tried it: what it wrote here spoke for it.
            for (noted in listOf(Trial(38, 40), null)) {
                notes.forget(model.name)
                if (noted != null) notes.tried(model.name, noted)
                assertTrue(reason, tryout.brokeOff(model, Complaint("x", reason)))
                assertEquals(broken, notes.of(model.name).trial)
                assertTrue("The engine goes by this note", notes.of(model.name).trial!!.goesLight(sharp = true))
                assertFalse("Once", tryout.brokeOff(model, Complaint("x", reason)))
                assertEquals(listOf("Συνηθισμένος", "Ελαφρύς").map { "Σε συνομιλία, $it τρόπος: $reason" }, notes.of(model.name).log.map { it.split(' ', limit = 4).last() })
            }
        }
        // The next conversation begins with a trial in that way.
        val ways = tryout.where({ error("Nobody asks") })
        assertEquals(Trial(39, 39, light = true) to listOf(true), tryout.of(model, again = false) to ways)

        // It was stopped, or the recording is to blame: nothing is noted. A file that cannot be read is the same file in both ways.
        for ((reason, lines) in listOf("" to 0, "sound: the recording cannot be read" to 0, "unreadable: x" to 1, "cpu: no library for it" to 1)) {
            notes.forget(model.name)
            assertFalse(reason, tryout.brokeOff(model, Complaint("x", reason)))
            assertEquals(null to lines, notes.of(model.name).let { it.trial to it.log.size })
        }
        // So are wrong numbers in the file.
        val bytes = model.file.readBytes()
        val whole = bytes + ByteArray(Fingerprint.PIECE)
        store.prints = listOf(Fingerprint(model.name, whole.size.toLong(), Marks().apply { add(whole, whole.size) }.all().toLongArray()))
        model.file.writeBytes(whole.copyOf().also { it[whole.size - 9] = 1 })
        notes.tried(model.name, Trial(33, 38, pieces = 2, hurt = 1))
        assertFalse(tryout.brokeOff(model, Complaint("x", "numbers: none")))
        assertEquals(Trial(33, 38, pieces = 2, hurt = 1), notes.of(model.name).trial)
        // And Whisper has only one way.
        bring("a.bin")
        assertFalse(tryout.brokeOff(ear("a.bin"), Complaint("x", "compute: whisper_full says -6")))
        assertTrue(notes.of("a.bin").run { trial == null && troubled })
    }

    @Test fun whoDiedInOneWayIsTriedInTheOtherNextTime() = runBlocking {
        bring("a.bin")
        val model = bringSharp("greek-nano.gguf")
        for (light in listOf(false, true)) {
            store.activate(ModelKind.Speech, model.name)
            // What a trial leaves behind that takes the whole app down.
            CrashGuard(context).begin(CrashGuard.Work.Trying, model.name + if (light) "?light" else "")
            appEnds(ApplicationExitInfo.REASON_CRASH_NATIVE, ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
            tryout().settled()
            val noted = notes.of(model.name)
            assertEquals(Trial(end = End.Fatal, light = light) to "a.bin", noted.trial to inUse())
            assertEquals("Once in each way", !light, noted.trial!!.mayYetWork(sharp = true))
            assertTrue(noted.details!!.contains("reason ${ApplicationExitInfo.REASON_CRASH_NATIVE}"))
        }
    }

    @Test fun whatAConversationHasShownIsNotedWithTheStateOfTheFile() = runBlocking {
        bring("a.bin")
        val model = bringSharp("greek-nano.gguf")
        val whole = model.file.readBytes()
        store.prints = listOf(Fingerprint(model.name, whole.size.toLong(), Marks().apply { add(whole, whole.size) }.all().toLongArray()))
        val tryout = tryout()
        notes.tried(model.name, Trial(39, 39, light = true, pieces = 1))
        tryout.retire(model, Trial(end = End.Broken))
        assertEquals("In the way in which it was at work", Trial(end = End.Broken, light = true, pieces = 1) to "a.bin", notes.of(model.name).trial to inUse())
        assertEquals(listOf("Σε συνομιλία, Ελαφρύς τρόπος: Broken"), notes.of(model.name).log.map { it.split(' ', limit = 4).last() })
        // What a trial has found out stands as it is, with its details.
        val found = Trial(3, 9, light = true, pieces = 1)
        notes.tried(model.name, found, "all about it")
        tryout.retire(model, found)
        assertEquals(found to "all about it", notes.of(model.name).let { it.trial to it.details })
    }
}

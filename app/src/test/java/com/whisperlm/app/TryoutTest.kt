package com.whisperlm.app

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.net.Uri
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.CrashGuard
import com.whisperlm.app.core.Wakefulness
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.domain.Trial
import com.whisperlm.app.domain.Trial.End
import com.whisperlm.app.ml.NativeRuntime
import com.whisperlm.app.ml.gpu.GpuProbe
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelImporter
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.whisper.WhisperEngine
import com.whisperlm.app.processing.KeepAlive
import com.whisperlm.app.processing.Tryout
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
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
    private fun tryout(importer: ModelImporter = ModelImporter(store, awake, scope)): Tryout {
        val runtime = NativeRuntime(context, files)
        val guard = CrashGuard(context)
        val llm = LlmEngine(runtime, store, settings, GpuProbe(context), keepAlive, guard, awake)
        return Tryout(context, scope, WhisperEngine(runtime, store, files), llm, importer, store, settings, notes, files, keepAlive, guard)
    }

    /** A Whisper model of this [name] whose copy into the app does not end before somebody says so. */
    private fun slowly(name: String, until: CountDownLatch): Uri {
        val uri = Uri.parse("content://chosen.test/$name")
        val whisper = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN).putInt(0x67676d6c).putInt(51_866).array()
        var opened = 0
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            // The first look tells what kind of file it is. The copy comes after it.
            val copy = opened++ > 0
            object : ByteArrayInputStream(whisper) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (copy) until.await()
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
        val importer = ModelImporter(store, awake, scope)
        val tryout = tryout(importer)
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
}

package com.whisperlm.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.CrashGuard
import com.whisperlm.app.core.CrashGuard.Work
import com.whisperlm.app.core.Journal
import com.whisperlm.app.core.Wakefulness
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.core.settings.EarNotes
import com.whisperlm.app.ml.NativeRuntime
import com.whisperlm.app.ml.gpu.GpuProbe
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.processing.KeepAlive
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class CrashGuardTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Every start of the app has a new guard. */
    private val guard get() = CrashGuard(context)

    private fun appEnds(reason: Int, process: String = context.packageName, importance: Int = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND, why: String? = null) {
        val info = ApplicationExitInfoBuilder.newBuilder().setProcessName(process).setReason(reason).setImportance(importance).setTimestamp(System.currentTimeMillis()).setDescription(why).build()
        shadowOf(context.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(info)
    }

    @Test fun countsHowOftenTheAppDiedOfTheSameThing() {
        assertEquals(0, guard.begin(Work.Listening, "7"))
        appEnds(ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals(1, guard.begin(Work.Listening, "7"))
        appEnds(ApplicationExitInfo.REASON_LOW_MEMORY)
        assertEquals(2, guard.begin(Work.Listening, "7"))
        // Something else has nothing to do with it.
        assertEquals(0, guard.begin(Work.Waking, "7"))
        assertEquals(0, guard.begin(Work.Listening, "8"))
    }

    @Test fun whatEndedInPeaceIsForgotten() {
        guard.begin(Work.Listening, "7")
        appEnds(ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals(1, guard.begin(Work.Listening, "7"))
        guard.end(Work.Listening)
        assertEquals(0, guard.begin(Work.Listening, "7"))
    }

    /** Somebody may ask for it without taking it out of the count. */
    @Test fun whoeverOnlyAsksChangesNothing() {
        assertNull(guard.lastDiedOf(Work.Waking))
        guard.begin(Work.Waking, "large.gguf")
        assertNull("The app is still there", guard.lastDiedOf(Work.Waking))
        appEnds(ApplicationExitInfo.REASON_LOW_MEMORY)
        repeat(2) { assertEquals("large.gguf", guard.lastDiedOf(Work.Waking)) }
        assertEquals(1, guard.begin(Work.Waking, "large.gguf"))
    }

    /** What is told about the last end of the app is told of one end once, however often the app is started before anybody opens that mind again. */
    @Test fun oneEndIsNotTakenForTwo() = runBlocking {
        val files = AppFiles(context)
        val settings = AppSettings(context)
        val store = ModelStore(context, files, settings, EarNotes(context))
        val awake = Wakefulness(context)
        fun start() = LlmEngine(context, NativeRuntime(context, files), store, files, settings, GpuProbe(context), KeepAlive(context, awake), CrashGuard(context), awake, Journal(context))
        suspend fun told() = start().run { hopeless() to troubles.value["large.gguf"] }

        guard.begin(Work.Waking, "large.gguf")
        appEnds(ApplicationExitInfo.REASON_LOW_MEMORY)
        val (none, first) = told()
        assertNull(none)
        assertTrue("$first", first!!.startsWith("Όσο δούλευε, η εφαρμογή έκλεισε απότομα."))
        assertTrue("From now on it is opened in the other way", settings.spares("large.gguf"))
        repeat(2) { assertEquals(null to null, told()) }

        // That was no help either.
        assertEquals("It is still counted", 1, guard.begin(Work.Waking, "large.gguf"))
        appEnds(ApplicationExitInfo.REASON_LOW_MEMORY)
        val (hopeless, second) = told()
        assertEquals("large.gguf", hopeless)
        assertTrue("$second", "Έγινε ξανά" in second!!)
    }

    /** Whoever deletes a mind does not wait for anything, and the one that was chosen after it stays as it is. */
    @Test fun aMindThatIsToBeDeletedIsLetGo() = runBlocking {
        val files = AppFiles(context)
        val settings = AppSettings(context)
        val awake = Wakefulness(context)
        val engine = LlmEngine(context, NativeRuntime(context, files), ModelStore(context, files, settings, EarNotes(context)), files, settings, GpuProbe(context), KeepAlive(context, awake), guard, awake, Journal(context))
        val (a, b) = listOf("a.gguf", "b.gguf").map { name -> File(files.models, "chat/$name").apply { parentFile!!.mkdirs(); writeText(name) } }
        // The engine itself is not here, so none of them opens. Who was asked for last still shows.
        assertEquals(false to a, engine.open(a) to engine.state.value.who)
        withTimeout(5_000) { engine.letGo(a) }
        assertEquals(LlmState.Asleep, engine.state.value)
        assertEquals(false to b, engine.open(b) to engine.state.value.who)
        withTimeout(5_000) { engine.letGo(a) }
        assertEquals(b, engine.state.value.who)
    }

    /** A phone with 12 GB tells its apps of a little less. What is larger than half of that stays in its file, and so does what was too much once. */
    @Test fun aMindThatIsLargeForThePhoneStaysInItsFile() {
        val fold = 11_500_000_000
        val minds = Recommended.of(ModelKind.Chat).associate { it.title to it.bytes }
        assertEquals(setOf("Gemma 4 · 12B"), minds.filterValues { LlmEngine.light(it, fold, tooMuch = false) }.keys)
        assertEquals(setOf("Gemma 4 · E2B", "Gemma 3 · 1B"), minds.filterValues { !LlmEngine.light(it, fold, tooMuch = true) }.keys)
    }

    /** Whoever was at work when the app died cannot say so. It is told the next time, once. */
    @Test fun theLastOneAtWorkIsNamedAfterwards() {
        assertNull(guard.diedOf(Work.Hearing))
        guard.begin(Work.Hearing, "large.gguf")
        appEnds(ApplicationExitInfo.REASON_LOW_MEMORY)
        assertNull("Somebody else was not", guard.diedOf(Work.Trying))
        assertEquals("large.gguf", guard.diedOf(Work.Hearing))
        assertNull(guard.diedOf(Work.Hearing))
        // It had finished before.
        guard.begin(Work.Hearing, "large.gguf")
        guard.end(Work.Hearing)
        appEnds(ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertNull(guard.diedOf(Work.Hearing))
    }

    @Test fun nobodyIsBlamedWhenTheAppWasClosed() {
        guard.begin(Work.Trying, "large.gguf")
        appEnds(ApplicationExitInfo.REASON_USER_REQUESTED)
        assertNull(guard.diedOf(Work.Trying))
    }

    /** Android takes away what nobody looks at when it wants the room or the battery. That says nothing about the work. */
    @Test fun whatAndroidTakesAwayInTheBackgroundIsNoDeath() {
        val takenAway = listOf(ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE)
        for (reason in takenAway) {
            guard.begin(Work.Trying, "large.gguf")
            appEnds(reason, importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
            assertNull("$reason", guard.diedOf(Work.Trying))
        }
        // On the screen, or with its notification up, the same end means that the work was too much.
        for (reason in takenAway) {
            for (importance in listOf(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND, ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE)) {
                guard.begin(Work.Trying, "large.gguf")
                appEnds(reason, importance = importance)
                assertEquals("$reason $importance", "large.gguf", guard.diedOf(Work.Trying))
            }
        }
    }

    /** Android 17 ends an app that asks for more memory than the phone allows to one, and has no number of its own for that at first. */
    @Test fun overTheLimitForMemoryIsADeath() {
        val limits = listOf(ApplicationExitInfo.REASON_OTHER to "MemoryLimiter:AnonSwap", 17 to null)
        for ((reason, why) in limits) {
            // A time of its own for each end, or the one before would count as well.
            Thread.sleep(5)
            guard.begin(Work.Trying, "large.gguf")
            appEnds(ApplicationExitInfo.REASON_OTHER, why = "something else")
            appEnds(reason, importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED, why = why)
            assertNull("In the background the limit is lower, and that says little about the work", guard.diedOf(Work.Trying))
            guard.begin(Work.Trying, "large.gguf")
            appEnds(reason, why = why)
            assertEquals("large.gguf", guard.diedOf(Work.Trying))
            assertTrue(guard.lastEnd(), guard.lastEnd().startsWith("reason $reason, ") && why.orEmpty() in guard.lastEnd())
        }
    }

    @Test fun aCrashIsOneWhereverTheAppWas() {
        guard.begin(Work.Hearing, "large.gguf")
        appEnds(ApplicationExitInfo.REASON_CRASH_NATIVE, importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
        assertEquals("large.gguf", guard.diedOf(Work.Hearing))
    }

    @Test fun closingTheAppIsNoCrash() {
        guard.begin(Work.Waking, "a.gguf")
        appEnds(ApplicationExitInfo.REASON_USER_REQUESTED)
        // The test of the graphics processor has a process of its own.
        appEnds(ApplicationExitInfo.REASON_CRASH_NATIVE, "${context.packageName}:gpu")
        assertEquals(0, guard.begin(Work.Waking, "a.gguf"))
    }
}

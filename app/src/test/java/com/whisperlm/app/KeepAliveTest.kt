package com.whisperlm.app

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Process
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.Notifications
import com.whisperlm.app.core.Wakefulness
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.llm.Opened
import com.whisperlm.app.ml.models.ModelImport
import com.whisperlm.app.processing.KeepAlive
import com.whisperlm.app.processing.Progress
import com.whisperlm.app.processing.RecordingState
import com.whisperlm.app.processing.Stage
import com.whisperlm.app.processing.Trying
import com.whisperlm.app.processing.fetching
import com.whisperlm.app.processing.goToForeground
import com.whisperlm.app.processing.goingOn
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class KeepAliveTest {
    class Worker : Service() {
        override fun onBind(intent: Intent?) = null
    }

    /** Android 15 refuses a service that does not say what it does, and the processing would end with the screen. */
    @Test fun theKindOfWorkArrivesUnchanged() {
        val service = Robolectric.buildService(Worker::class.java).create().get()
        val notification = NotificationCompat.Builder(service, "channel").setSmallIcon(android.R.drawable.ic_menu_help).build()
        for (kind in listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)) {
            service.goToForeground(1, notification, kind)
            assertEquals(kind, service.foregroundServiceType)
        }
    }

    /** Whoever has the phone in the pocket only sees the notification. */
    @Test fun theNotificationSaysWhatTheEarIsDoing() {
        val notifications = Notifications(ApplicationProvider.getApplicationContext())
        fun words(state: RecordingState.Active) = notifications.recording(state).extras.let {
            "${it.getCharSequence(NotificationCompat.EXTRA_TITLE)} / ${it.getCharSequence(NotificationCompat.EXTRA_TEXT)}"
        }
        assertEquals("Η Μνήμη ακούει / Δεν χάνεται λέξη, και με κλειστή οθόνη", words(RecordingState.Active(65_000, 0.4f, paused = false)))
        assertEquals("Δεν φτάνει ήχος στη Μνήμη / Γίνεται κλήση ή είναι κλειστό το μικρόφωνο;", words(RecordingState.Active(65_000, 0f, paused = false, cutOff = true)))
        assertEquals("Η ακοή περιμένει / Σε παύση στο 01:05", words(RecordingState.Active(65_000, 0f, paused = true)))
        fun title(progress: Progress?) = notifications.processing(progress).extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString()
        val writing = Progress(Stage.Words, 0.4f)
        assertEquals(
            listOf("Γράφω όσα ειπώθηκαν", "Ακούω ξανά ολόκληρη την ηχογράφηση", "Δοκιμάζω το μοντέλο ακοής"),
            listOf(writing, writing.copy(again = true), writing.copy(trying = true)).map(::title),
        )
        // A trial on its own has no conversation to tell of. One that is being written down comes first.
        assertEquals("Δοκιμάζω το μοντέλο ακοής", title(goingOn(emptyMap(), Trying("large.gguf", 0.5f))))
        assertEquals("Γράφω όσα ειπώθηκαν", title(goingOn(mapOf(7L to writing), Trying("large.gguf"))))
        assertNull(goingOn(emptyMap(), null))
        // Before both of them comes a file that somebody has just handed over, for as long as it is being copied.
        assertNull(goingOn(mapOf(7L to writing), Trying("large.gguf"), ModelImport(0.2f, name = "Gemma 4 · 12B")))
        assertEquals(writing, goingOn(mapOf(7L to writing), null, ModelImport(1f, arrived = true)))
    }

    /** A model on its way in, or one that is being opened, is told of when there is no conversation to tell of. */
    @Test fun theNotificationSaysWhatBecomesOfAModel() {
        val mind = File("/models/gemma-3-1b-it-qat-Q4_0.gguf")
        assertEquals("Αντιγράφω το Gemma 4 · 12B" to 0.37f, fetching(ModelImport(0.37f, name = "Gemma 4 · 12B"), LlmState.Waking(0.2f, mind)))
        assertEquals("Αντιγράφω το μοντέλο" to 0f, fetching(ModelImport(0f), LlmState.Asleep))
        assertEquals("Ανοίγει το gemma-3-1b-it-qat-Q4_0" to 0.2f, fetching(ModelImport(1f, arrived = true), LlmState.Waking(0.2f, mind)))
        assertEquals("Μετράω πόσο γρήγορα γράφει το gemma-3-1b-it-qat-Q4_0" to null, fetching(null, LlmState.Tuning(mind)))
        for (still in listOf(LlmState.Asleep, LlmState.Missing, LlmState.Failed("x", mind))) assertNull(fetching(ModelImport(0f, "x"), still))

        val shown = Notifications(ApplicationProvider.getApplicationContext()).fetching("Αντιγράφω το Gemma 4 · 12B", 0.37f).extras
        assertEquals("Αντιγράφω το Gemma 4 · 12B", shown.getCharSequence(NotificationCompat.EXTRA_TITLE).toString())
        assertEquals(listOf(100, 37), listOf(shown.getInt(NotificationCompat.EXTRA_PROGRESS_MAX), shown.getInt(NotificationCompat.EXTRA_PROGRESS)))
    }

    /** Of two files one is ready and the other has not come in. Whoever has left the app is to read both, and none of it once they are back. */
    @Test fun goodNewsOfAModelDoesNotHideWhatWentWrong() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val own = ActivityManager.RunningAppProcessInfo(context.packageName, Process.myPid(), arrayOf(context.packageName))
        fun appIs(importance: Int) = shadowOf(context.getSystemService(ActivityManager::class.java)).setProcesses(listOf(own.apply { this.importance = importance }))
        fun told() = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.map { "${it.extras.getCharSequence(NotificationCompat.EXTRA_TITLE)}" }.toSet()
        val notifications = Notifications(context)
        val missed = "Το Nano δεν ήρθε όπως έπρεπε"
        fun tell(what: Opened) {
            notifications.model(missed, "", "workshop", missed = true)
            notifications.model(what.inWords(), "", "oracle")
        }

        appIs(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
        tell(Opened(File("/models/large.gguf"), works = true))
        assertEquals("The app says it itself", emptySet<String>(), told())
        appIs(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE)
        tell(Opened(File("/models/large.gguf"), works = true))
        assertEquals(setOf(missed, "Το large άνοιξε και είναι έτοιμο"), told())
        // A damaged file opens like any other. That is not to be called ready.
        tell(Opened(File("/models/large.gguf"), works = true, hurt = true))
        assertEquals(setOf(missed, "Το large άνοιξε, αλλά το αρχείο του χάλασε στη λήψη"), told())
        tell(Opened(File("/models/large.gguf"), works = false))
        assertEquals(setOf(missed, "Το large δεν άνοιξε"), told())
        notifications.seen()
        assertEquals(emptySet<String>(), told())
    }

    /** Copying a file keeps the app alive, but nobody has to wait for it. */
    @Test fun aCopyLastsWithoutKeepingThePhoneBusy() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val keepAlive = KeepAlive(context, Wakefulness(context))
        val copied = CompletableDeferred<Int>()
        val copy = async { keepAlive.whileFetching { copied.await() } }
        runCurrent()
        assertEquals(false to true, keepAlive.busy.value to keepAlive.lasting.value)
        assertEquals("com.whisperlm.app.processing.ProcessingService", shadowOf(context).nextStartedService.component?.className)
        // A conversation that begins and ends next to it changes nothing for the copy.
        keepAlive.whileWorking { assertEquals(true to true, keepAlive.busy.value to keepAlive.lasting.value) }
        assertEquals(false to true, keepAlive.busy.value to keepAlive.lasting.value)
        copied.complete(7)
        assertEquals(7, copy.await())
        assertEquals(false to false, keepAlive.busy.value to keepAlive.lasting.value)
    }

    /** A trial may still run when a conversation begins: the end of one is not the end of both. */
    @Test fun itIsBusyUntilTheLastWorkIsDone() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val keepAlive = KeepAlive(context, Wakefulness(context))
        val trial = CompletableDeferred<Unit>()
        val conversation = CompletableDeferred<Unit>()
        assertFalse(keepAlive.busy.value)
        assertTrue("A test has nothing behind which the app could be", keepAlive.inFront)
        val first = launch { keepAlive.whileWorking { trial.await() } }
        runCurrent()
        assertTrue(keepAlive.busy.value)
        // Half a minute as well: whoever goes to fetch the next model meanwhile must not bring the trial to a halt.
        assertEquals("com.whisperlm.app.processing.ProcessingService", shadowOf(context).nextStartedService.component?.className)
        val second = launch { keepAlive.whileWorking { conversation.await() } }
        runCurrent()
        assertEquals("com.whisperlm.app.processing.ProcessingService", shadowOf(context).nextStartedService.component?.className)
        trial.complete(Unit)
        first.join()
        assertTrue(keepAlive.busy.value)
        conversation.complete(Unit)
        second.join()
        assertFalse(keepAlive.busy.value)
        // Work that goes wrong is over as well.
        runCatching { keepAlive.whileWorking { error("x") } }
        assertFalse(keepAlive.busy.value)
    }

    /** With the screen off, the phone would fall asleep in the middle of a transcription. */
    @Test fun theProcessorStaysAwakeUntilTheWorkIsDone() {
        val held = Wakefulness(ApplicationProvider.getApplicationContext()).hold("test")
        val lock = ShadowPowerManager.getLatestWakeLock()
        assertTrue(lock.isHeld)
        held.close()
        assertFalse(lock.isHeld)
        held.close()
    }
}

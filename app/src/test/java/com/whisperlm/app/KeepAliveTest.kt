package com.whisperlm.app

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.Notifications
import com.whisperlm.app.core.Wakefulness
import com.whisperlm.app.processing.KeepAlive
import com.whisperlm.app.processing.Progress
import com.whisperlm.app.processing.RecordingState
import com.whisperlm.app.processing.Stage
import com.whisperlm.app.processing.Trying
import com.whisperlm.app.processing.goToForeground
import com.whisperlm.app.processing.goingOn
import kotlinx.coroutines.CompletableDeferred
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

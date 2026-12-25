package com.whisperlm.app

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.Notifications
import com.whisperlm.app.core.Wakefulness
import com.whisperlm.app.processing.RecordingState
import com.whisperlm.app.processing.goToForeground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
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

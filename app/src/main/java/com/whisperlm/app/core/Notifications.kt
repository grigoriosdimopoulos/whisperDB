package com.whisperlm.app.core

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateUtils
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.whisperlm.app.MainActivity
import com.whisperlm.app.R
import com.whisperlm.app.processing.Progress
import com.whisperlm.app.processing.RecordingService
import com.whisperlm.app.processing.RecordingState
import com.whisperlm.app.processing.Stage
import com.whisperlm.app.ui.navigation.Places
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class Notifications @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    init {
        manager.createNotificationChannelsCompat(
            listOf(
                NotificationChannelCompat.Builder(RECORDING_CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName("Ηχογράφηση").setShowBadge(false).build(),
                NotificationChannelCompat.Builder(PROCESSING_CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName("Επεξεργασία συνομιλιών και μοντέλων").setShowBadge(false).build(),
                NotificationChannelCompat.Builder(READY_CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName("Έτοιμες συνομιλίες και μοντέλα").build(),
            ),
        )
    }

    fun recording(now: RecordingState.Active): Notification =
        NotificationCompat.Builder(context, RECORDING_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ACCENT)
            .setContentTitle(if (now.paused) "Η ακοή περιμένει" else if (now.cutOff) "Δεν φτάνει ήχος στη Μνήμη" else "Η Μνήμη ακούει")
            .setContentText(
                when {
                    now.paused -> "Σε παύση στο ${DateUtils.formatElapsedTime(now.elapsedMs / 1000)}"
                    now.cutOff -> "Γίνεται κλήση ή είναι κλειστό το μικρόφωνο;"
                    else -> "Δεν χάνεται λέξη, και με κλειστή οθόνη"
                },
            )
            // This clock runs by itself; nothing has to be sent every second.
            .setUsesChronometer(!now.paused)
            .setShowWhen(!now.paused)
            .setWhen(System.currentTimeMillis() - now.elapsedMs)
            .setGroup(RECORDING_CHANNEL)
            .setContentIntent(openApp("hearing", 0))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, if (now.paused) "Συνέχεια" else "Παύση", service(RecordingService.ACTION_PAUSE))
            .addAction(0, "Τέλος", service(RecordingService.ACTION_STOP))
            .build()

    fun processing(progress: Progress?): Notification =
        NotificationCompat.Builder(context, PROCESSING_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ACCENT)
            .setContentTitle(
                when (progress?.stage) {
                    Stage.Voices -> "Ξεχωρίζω τις φωνές"
                    Stage.Words -> when {
                        progress.trying -> "Δοκιμάζω το μοντέλο ακοής"
                        progress.again -> "Ακούω ξανά ολόκληρη την ηχογράφηση"
                        else -> "Γράφω όσα ειπώθηκαν"
                    }
                    else -> "Σχηματίζεται ανάμνηση"
                },
            )
            .setProgress(100, ((progress?.fraction ?: 0f) * 100).toInt(), progress == null || progress.fraction <= 0f)
            .setShowWhen(false)
            // Without a group of its own, Android would fold it together with a recording and hide one of them.
            .setGroup(PROCESSING_CHANNEL)
            .setContentIntent(openApp("dialogues", 1))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()

    /** A model on its way in, or being opened: [what] is going on, and how far it is, null when nobody can say. */
    fun fetching(what: String, fraction: Float?): Notification =
        NotificationCompat.Builder(context, PROCESSING_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ACCENT)
            .setContentTitle(what)
            .setContentText("Μπορείς να κάνεις κάτι άλλο, συνεχίζω εδώ.")
            .setProgress(100, ((fraction ?: 0f) * 100).toInt(), fraction == null || fraction <= 0f)
            .setShowWhen(false)
            .setGroup(PROCESSING_CHANNEL)
            .setContentIntent(openApp(Places.WORKSHOP, 2))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()

    /**
     * Says that a conversation can be read now, unless the app is on the screen and says it itself.
     *
     * @param words whether anything was said in it
     * @param kept nothing was understood this time, and the text that was there before stays
     */
    fun understood(id: Long, title: String, words: Boolean, kept: Boolean = false) {
        if (watched) return
        update(
            READY + (id % 1_000).toInt(),
            NotificationCompat.Builder(context, READY_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(ACCENT)
                .setContentTitle(if (words) "Η ανάμνηση σχηματίστηκε" else if (kept) "Δεν ξεχώρισα λόγια. Το κείμενο έμεινε όπως ήταν" else "Δεν ξεχώρισα λόγια")
                .setContentText(title)
                .setContentIntent(openApp("dialogue/$id", READY + (id % 1_000).toInt()))
                .setAutoCancel(true)
                .build(),
        )
    }

    /**
     * How it ended with a model that somebody has chosen, unless the app is on the screen and says it itself. A touch leads to [place].
     *
     * @param missed it did not come in as it should. Of two files one may be ready and the other not here: then both are to be read.
     */
    fun model(what: String, more: String, place: String, missed: Boolean = false) {
        if (watched) return
        val id = if (missed) MISSED else MODEL
        update(
            id,
            NotificationCompat.Builder(context, READY_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(ACCENT)
                .setContentTitle(what)
                .setContentText(more)
                .setContentIntent(openApp(place, id))
                .setAutoCancel(true)
                .build(),
        )
    }

    /** Somebody has opened the app. What there is to say about the models is said there, and what was said here may soon not be true any more. */
    fun seen() {
        manager.cancel(MODEL)
        manager.cancel(MISSED)
    }

    /** Whether the app is on the screen. */
    private val watched: Boolean
        get() = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

    fun update(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        manager.notify(id, notification)
    }

    private fun openApp(place: String, code: Int): PendingIntent = PendingIntent.getActivity(
        context, code,
        Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_PLACE, place).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun service(action: String): PendingIntent = PendingIntent.getService(
        context, 1, Intent(context, RecordingService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val RECORDING = 1
        const val PROCESSING = 2
        private const val MODEL = 3
        private const val MISSED = 4
        private const val READY = 1_000
        private const val RECORDING_CHANNEL = "recording"
        private const val PROCESSING_CHANNEL = "processing"
        private const val READY_CHANNEL = "ready"
        private const val ACCENT = 0xFFF4C667.toInt()
    }
}

package com.whisperlm.app.processing

import android.app.ActivityManager
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.whisperlm.app.core.Notifications
import com.whisperlm.app.core.Wakefulness
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

/** Tells Android that we are busy, so it does not stop the app while the screen is off. */
@Singleton
class KeepAlive @Inject constructor(@ApplicationContext private val context: Context, private val wakefulness: Wakefulness) {
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    /** How many pieces of work are going on: a trial may still run when a conversation begins. */
    private var works = 0

    /** Whether the app is on the screen. Only what begins there may ask Android for time to go on when somebody leaves. */
    val inFront: Boolean
        get() = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

    /** Whether a recording is being made. Nothing heavy is to begin by itself then: should it bring the app down, the rest of the conversation would be lost. */
    val recording: Boolean get() = wakefulness.holds("recording")

    suspend fun whileWorking(block: suspend () -> Unit) = counted {
        // Not allowed from the background; then the work simply runs for as long as Android lets us.
        runCatching { ContextCompat.startForegroundService(context, Intent(context, ProcessingService::class.java)) }
        wakefulness.hold("processing").use { block() }
        // The service stops itself. Stopping it from here before it has shown its notification would crash the app.
    }

    private suspend fun counted(block: suspend () -> Unit) {
        count(1)
        try {
            block()
        } finally {
            count(-1)
        }
    }

    @Synchronized
    private fun count(change: Int) {
        works += change
        _busy.value = works > 0
    }
}

/**
 * ServiceCompat silently drops the kinds of work it does not know yet, such as media
 * processing, and Android refuses a service without a kind.
 */
fun Service.goToForeground(id: Int, notification: Notification, kind: Int) {
    if (Build.VERSION.SDK_INT >= 29) startForeground(id, notification, kind) else startForeground(id, notification)
}

/** What the notification tells: how far the conversation is that is being written down, or else the trial of a hearing model on its own. */
internal fun goingOn(conversations: Map<Long, Progress>, trial: Trying?): Progress? =
    conversations.values.maxByOrNull { it.stage.ordinal } ?: trial?.let { Progress(Stage.Words, it.fraction, trying = true) }

/** Has no logic of its own: it shows the progress and keeps the process alive. */
@AndroidEntryPoint
class ProcessingService : Service() {
    @Inject lateinit var processor: Processor
    @Inject lateinit var tryout: Tryout
    @Inject lateinit var keepAlive: KeepAlive
    @Inject lateinit var notifications: Notifications
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android gives each kind of work a few hours a day. When the first are used up, the second may still do.
        val kinds = when {
            Build.VERSION.SDK_INT >= 35 -> listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            Build.VERSION.SDK_INT >= 29 -> listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> listOf(0)
        }
        val notification = notifications.processing(goingOn(processor.progress.value, tryout.running.value))
        val shown = kinds.any { kind -> runCatching { goToForeground(Notifications.PROCESSING, notification, kind) }.isSuccess }
        if (!shown) {
            stopSelf()
            return START_NOT_STICKY
        }
        scope.coroutineContext.cancelChildren()
        val news = scope.launch {
            combine(processor.progress, tryout.running, ::goingOn).sample(1_000).collect { now ->
                now?.let { notifications.update(Notifications.PROCESSING, notifications.processing(it)) }
            }
        }
        scope.launch {
            keepAlive.busy.first { !it }
            // In this order: news that came after the end would leave a notification behind that nobody takes away.
            news.cancel()
            ServiceCompat.stopForeground(this@ProcessingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /** Android allows this kind of work a few hours a day; the rest continues while the app is open. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

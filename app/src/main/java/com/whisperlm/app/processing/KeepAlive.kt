package com.whisperlm.app.processing

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.whisperlm.app.core.Notifications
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

/** Tells Android that we are busy, so it does not stop the app while the screen is off. */
@Singleton
class KeepAlive @Inject constructor(@ApplicationContext private val context: Context) {
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    suspend fun whileWorking(block: suspend () -> Unit) {
        _busy.value = true
        try {
            // Not allowed from the background; then the work simply runs for as long as Android lets us.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ProcessingService::class.java)) }
            block()
        } finally {
            // The service stops itself. Stopping it from here before it has shown its notification would crash the app.
            _busy.value = false
        }
    }
}

/** Has no logic of its own: it shows the progress and keeps the process alive. */
@AndroidEntryPoint
class ProcessingService : Service() {
    @Inject lateinit var processor: Processor
    @Inject lateinit var keepAlive: KeepAlive
    @Inject lateinit var notifications: Notifications
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = when {
            Build.VERSION.SDK_INT >= 35 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> 0
        }
        val shown = runCatching {
            ServiceCompat.startForeground(this, Notifications.PROCESSING, notifications.processing(null), type)
        }.isSuccess
        if (!shown) {
            stopSelf()
            return START_NOT_STICKY
        }
        scope.coroutineContext.cancelChildren()
        val news = scope.launch {
            processor.progress.sample(1_000).collect { all ->
                all.values.maxByOrNull { it.stage.ordinal }?.let { notifications.update(Notifications.PROCESSING, notifications.processing(it)) }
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

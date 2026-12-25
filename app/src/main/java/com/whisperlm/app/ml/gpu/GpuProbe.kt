package com.whisperlm.app.ml.gpu

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import com.whisperlm.app.ml.llm.Tuning
import com.whisperlm.app.ml.llm.Tuning.GpuResult
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Asks [GpuProbeService] whether the graphics processor of this phone can be trusted with a model. */
@Singleton
class GpuProbe @Inject constructor(@ApplicationContext private val context: Context) {

    suspend fun run(model: File, before: Tuning): Tuning = withContext(Dispatchers.Main) {
        val answer = try {
            withTimeoutOrNull(TIME_LIMIT_MS) { ask(model, before) }
        } finally {
            endProcess()
        }
        val result = answer?.getString(GpuProbeService.RESULT)?.let(GpuResult::valueOf)
        before.copy(
            gpu = result ?: GpuResult.Crashed,
            gpuName = answer?.getString(GpuProbeService.NAME).orEmpty(),
            gpuPromptSpeed = answer?.getFloat(GpuProbeService.PROMPT_SPEED) ?: 0f,
            gpuOutputSpeed = answer?.getFloat(GpuProbeService.OUTPUT_SPEED) ?: 0f,
        )
    }

    /** Null when the other process did not survive. */
    private suspend fun ask(model: File, tuning: Tuning): Bundle? = suspendCancellableCoroutine { continuation ->
        val connection = object : ServiceConnection {
            private var open = true

            fun finish(answer: Bundle?) {
                close()
                if (continuation.isActive) continuation.resume(answer)
            }

            fun close() {
                if (!open) return
                open = false
                runCatching { context.unbindService(this) }
            }

            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val task = Message.obtain().apply {
                    data = Bundle().apply {
                        putString(GpuProbeService.MODEL, model.path)
                        putInt(GpuProbeService.THREADS, tuning.threads)
                        putInt(GpuProbeService.THREADS_BATCH, tuning.threadsBatch)
                    }
                    replyTo = Messenger(
                        Handler(Looper.getMainLooper()) {
                            finish(it.data)
                            true
                        },
                    )
                }
                try {
                    Messenger(service).send(task)
                } catch (_: RemoteException) {
                    finish(null)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) = finish(null)
            override fun onBindingDied(name: ComponentName?) = finish(null)
            override fun onNullBinding(name: ComponentName?) = finish(null)
        }
        continuation.invokeOnCancellation { Handler(Looper.getMainLooper()).post(connection::close) }
        if (!context.bindService(Intent(context, GpuProbeService::class.java), connection, Context.BIND_AUTO_CREATE)) connection.finish(null)
    }

    /** Gives back the memory at once, also when the driver hangs. */
    private fun endProcess() {
        val processes = context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()
        processes.firstOrNull { it.processName == "${context.packageName}:gpu" }?.let { Process.killProcess(it.pid) }
    }

    private companion object {
        /** Translating the programs for a driver takes up to a minute the first time. */
        const val TIME_LIMIT_MS = 240_000L
    }
}

package com.whisperlm.app.ml.gpu

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.ml.NativeRuntime
import com.whisperlm.app.ml.llm.LlamaNative
import com.whisperlm.app.ml.llm.LlmMessage
import com.whisperlm.app.ml.llm.Tuning.GpuResult

/**
 * Lets the graphics processor and the processor do the same small task with the same
 * model and compares what they say and how fast they are.
 *
 * This runs in a process of its own (see the manifest): a faulty graphics driver does
 * not report an error, it ends the process it lives in, and that must not be the app.
 */
class GpuProbeService : Service() {
    private val worker = HandlerThread("gpu-probe").apply { start() }
    private val messenger by lazy {
        Messenger(
            Handler(worker.looper) { message ->
                val answer = Bundle()
                try {
                    test(message.data, answer)
                } catch (_: Exception) {
                    answer.putString(RESULT, GpuResult.Unavailable.name)
                }
                try {
                    message.replyTo?.send(Message.obtain().apply { data = answer })
                } catch (_: RemoteException) {
                    // Nobody is waiting any more.
                }
                true
            },
        )
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun test(task: Bundle, answer: Bundle) {
        val model = task.getString(MODEL)!!
        val threads = task.getInt(THREADS)
        val threadsBatch = task.getInt(THREADS_BATCH)
        val runtime = NativeRuntime(applicationContext, AppFiles(applicationContext))
        val gpu = if (runtime.available) runtime.initGpu() else null
        if (gpu == null || !load(model, threads, threadsBatch, true)) {
            answer.putString(RESULT, GpuResult.Unavailable.name)
            return
        }
        answer.putString(NAME, gpu)
        val said = count()
        // The first run also translated the programs for this driver; this one shows the real speed.
        val speed = LlamaNative.nativeBench(256, 24)
        LlamaNative.nativeUnload()
        val right = load(model, threads, threadsBatch, false) && sameWords(count(), said)
        LlamaNative.nativeUnload()
        answer.putString(RESULT, if (right) GpuResult.Works.name else GpuResult.Wrong.name)
        answer.putFloat(PROMPT_SPEED, speed[0])
        answer.putFloat(OUTPUT_SPEED, speed[1])
    }

    /** For the few words that the processor has to say, the model stays in its file: a second copy of a large one might not fit. */
    private fun load(model: String, threads: Int, threadsBatch: Int, gpu: Boolean) =
        LlamaNative.nativeLoad(model.toByteArray(), 1024, threads, threadsBatch, gpu, !gpu, ByteArray(0), null) == null

    /** A task with only one right answer, so that rounding differences cannot change it. */
    private fun count(): String {
        val out = StringBuilder()
        LlamaNative.nativeGenerate(
            arrayOf(LlmMessage.USER.toByteArray()), arrayOf("Count from 1 to 12, separated by commas. Write only the numbers.".toByteArray()),
            48, 0f, 1, 1f, 0f, 1f, 1,
            object : LlamaNative.GenerateListener {
                override fun onPrompt(done: Int, total: Int) = true
                override fun onText(utf8: ByteArray): Boolean {
                    out.append(String(utf8, Charsets.UTF_8))
                    return true
                }
            },
        )
        return out.toString()
    }

    override fun onDestroy() {
        worker.quitSafely()
        super.onDestroy()
    }

    companion object {
        const val MODEL = "model"
        const val THREADS = "threads"
        const val THREADS_BATCH = "threads_batch"
        const val RESULT = "result"
        const val NAME = "name"
        const val PROMPT_SPEED = "prompt_speed"
        const val OUTPUT_SPEED = "output_speed"

        /** Broken arithmetic gives gibberish from the first word on; two right answers differ at most near their end. */
        internal fun sameWords(a: String, b: String): Boolean {
            val x = a.filter(Char::isLetterOrDigit)
            val y = b.filter(Char::isLetterOrDigit)
            val length = maxOf(x.length, y.length)
            return x.length >= 4 && x.commonPrefixWith(y).length >= length * 0.7f
        }
    }
}

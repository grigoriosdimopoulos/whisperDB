package com.whisperlm.app.core

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Remembers heavy work that has begun and not ended. Something that brings the whole app
 * down (a damaged file, a model too big for this phone) must not do so at every start.
 */
@Singleton
class CrashGuard @Inject constructor(@ApplicationContext private val context: Context) {
    enum class Work { Listening, Waking }

    /** Notes that [work] on [subject] begins. Returns how many times in a row the app has died of exactly that. */
    @Synchronized
    fun begin(work: Work, subject: String): Int {
        val note = file(work)
        val (deaths, before) = runCatching { note.readText().split('\n', limit = 2) }.getOrNull()?.takeIf { it.size == 2 }
            ?.let { (it[0].toIntOrNull() ?: 0) to it[1] } ?: (0 to null)
        val now = if (before == subject) deaths + (if (diedSince(note.lastModified())) 1 else 0) else 0
        // On the disk before anything can happen, or it would be of no use.
        runCatching { note.outputStream().use { it.write("$now\n$subject".toByteArray()); it.fd.sync() } }
        return now
    }

    /** It ended, well or badly, and the app is still there. */
    @Synchronized
    fun end(work: Work) {
        file(work).delete()
    }

    /** Whether the app came to a bad end after [time]. Somebody closing it is not one. Before Android 11 nobody can tell. */
    private fun diedSince(time: Long): Boolean {
        if (Build.VERSION.SDK_INT < 30) return true
        val exits = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 16)
        return exits.any { it.processName == context.packageName && it.timestamp >= time && it.reason in BAD_ENDS }
    }

    private fun file(work: Work) = File(context.noBackupFilesDir, "begun-${work.name.lowercase()}")

    companion object {
        /** After so many deaths we only try again when somebody asks for it. */
        const val ENOUGH = 2

        private val BAD_ENDS = setOf(
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
        )
    }
}

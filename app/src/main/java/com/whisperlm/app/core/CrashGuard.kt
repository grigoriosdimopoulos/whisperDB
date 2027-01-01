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
    enum class Work {
        /** Everything that is done for one conversation. */
        Listening,

        /** One hearing model at work on a conversation. */
        Hearing,

        /** One hearing model at work on the recording that comes with the app. */
        Trying,

        /** A chat model being read and measured. */
        Waking,
    }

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

    /** What [work] was being done on when the app came to a bad end the last time, if it was. Tells it once. */
    @Synchronized
    fun diedOf(work: Work): String? = lastDiedOf(work).also { file(work).delete() }

    /** The same for whoever only wants to know: [begin] goes on counting. */
    @Synchronized
    fun lastDiedOf(work: Work): String? {
        val note = file(work)
        val subject = runCatching { note.readText().split('\n', limit = 2)[1] }.getOrNull() ?: return null
        return subject.takeIf { diedSince(note.lastModified()) }
    }

    /**
     * Whether the app came to a bad end after [time]. Somebody closing it is not one. Neither is Android taking the
     * app away while nobody looked at it and it had not said that it was busy: that happens to the best, and says
     * nothing about the work. Before Android 11 nobody can tell.
     */
    private fun diedSince(time: Long): Boolean {
        if (Build.VERSION.SDK_INT < 30) return true
        val exits = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 16)
        return exits.any {
            it.processName == context.packageName && it.timestamp >= time &&
                (it.reason in CRASHES || (it.reason in TAKEN_AWAY || it.overLimit) && it.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
        }
    }

    /** What Android says about the last end of the app, for whoever is to find out why. */
    fun lastEnd(): String {
        if (Build.VERSION.SDK_INT < 30) return ""
        val end = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 16).firstOrNull { it.processName == context.packageName } ?: return ""
        return "reason ${end.reason}, status ${end.status}, importance ${end.importance}, pss ${end.pss / 1024} MB, rss ${end.rss / 1024} MB, ${end.description.orEmpty()}"
    }

    /** Android 17 ends an app whose own memory grows beyond what the phone allows to one, and at first gave no reason of its own for that. */
    private val ApplicationExitInfo.overLimit: Boolean
        get() = reason == MEMORY_LIMITER || reason == ApplicationExitInfo.REASON_OTHER && "MemoryLimiter" in description.orEmpty()

    private fun file(work: Work) = File(context.noBackupFilesDir, "begun-${work.name.lowercase()}")

    companion object {
        /** After so many deaths we only try again when somebody asks for it. */
        const val ENOUGH = 2

        /** ApplicationExitInfo.REASON_MEMORY_LIMITER, which is newer than what the app is built with. */
        private const val MEMORY_LIMITER = 17

        private val CRASHES = setOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR)

        /** How Android ends an app that asks too much of the phone. It does the same to one in the background when it wants the room. */
        private val TAKEN_AWAY = setOf(ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE)
    }
}

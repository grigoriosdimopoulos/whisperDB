package com.whisperlm.app.core

import android.content.Context
import android.os.PowerManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the processor running while the screen is off. Otherwise the phone falls asleep
 * in the middle of the work, even when a service says that there is some.
 */
@Singleton
class Wakefulness @Inject constructor(@ApplicationContext context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)

    /** The locks that are held now, and for which work. */
    private val held = ConcurrentHashMap<PowerManager.WakeLock, String>()

    /** Until it is closed. Should that be forgotten, it ends by itself after a long day. */
    fun hold(work: String): Closeable {
        val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mneme:$work")
        lock.setReferenceCounted(false)
        lock.acquire(LONGEST_MS)
        held[lock] = work
        return Closeable {
            held -= lock
            if (lock.isHeld) lock.release()
        }
    }

    /** Whether this [work] is going on. */
    fun holds(work: String): Boolean = work in held.values

    private companion object {
        const val LONGEST_MS = 12 * 3_600_000L
    }
}

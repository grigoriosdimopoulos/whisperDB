package com.whisperlm.app.core

import android.app.ActivityManager
import android.content.Context

/** The chat model and a hearing model together may not fit into the memory of a small phone. */
fun Context.memoryIsTight(): Boolean {
    val info = memory()
    return info.lowMemory || info.availMem < 3L shl 30
}

fun Context.memory(): ActivityManager.MemoryInfo = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }

/** Whether [bytes] more would leave the system enough for everybody else. */
fun Context.hasRoomFor(bytes: Long): Boolean = memory().let { !it.lowMemory && it.availMem - it.threshold > bytes }

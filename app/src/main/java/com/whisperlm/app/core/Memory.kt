package com.whisperlm.app.core

import android.app.ActivityManager
import android.content.Context

/** The chat model and a hearing model together may not fit into the memory of a small phone. */
fun Context.memoryIsTight(): Boolean {
    val info = ActivityManager.MemoryInfo()
    getSystemService(ActivityManager::class.java).getMemoryInfo(info)
    return info.lowMemory || info.availMem < 3L shl 30
}

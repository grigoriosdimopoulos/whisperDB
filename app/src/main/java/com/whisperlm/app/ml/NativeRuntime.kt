package com.whisperlm.app.ml

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.whisperlm.app.core.files.AppFiles
import com.whisperlm.app.core.memory
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Loads our C++ library and the ggml processor plugin that fits this phone. */
@Singleton
class NativeRuntime @Inject constructor(@ApplicationContext private val context: Context, private val files: AppFiles) {

    /** False on a processor we have no library for. */
    val available: Boolean by lazy {
        try {
            System.loadLibrary("mneme")
            nativeInit(files.libraries.path.toByteArray())
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    val cpuFeatures: String by lazy { if (available) String(nativeCpuFeatures()) else "" }

    /** All cores, fast cores. */
    val cores: Pair<Int, Int> by lazy {
        if (available) nativeCpuCores().let { it[0] to it[1] } else Runtime.getRuntime().availableProcessors().let { it to it }
    }

    /** The phone in two lines, for whoever is to find out why something does not work on it. */
    fun described(): String {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        val (all, fast) = cores
        return "Μνήμη $version, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n" +
            "RAM ${context.memory().totalMem shr 20} MB, $cpuFeatures, $all πυρήνες, $fast γρήγοροι"
    }

    /**
     * Starts the graphics driver and returns its name, or null when there is none
     * that can be used. A broken driver can take the whole process down with it, so
     * the first call on a phone happens in a process of its own, see GpuProbe.
     */
    fun initGpu(): String? =
        if (available) nativeInitGpu(files.libraries.path.toByteArray(), files.gpuCache.path.toByteArray())?.let(::String) else null

    /** Whether C++ code brought the app down the last time it ran. Before Android 11 nobody can tell, so it is assumed. */
    fun crashedLastTime(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return true
        val exits = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 8)
        return exits.firstOrNull { it.processName == context.packageName }?.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
    }

    private companion object {
        @JvmStatic external fun nativeInit(libraryDir: ByteArray): Boolean
        @JvmStatic external fun nativeInitGpu(libraryDir: ByteArray, cacheDir: ByteArray): ByteArray?
        @JvmStatic external fun nativeCpuFeatures(): ByteArray
        @JvmStatic external fun nativeCpuCores(): IntArray
    }
}

/** Stands between several texts that go over to C++ as one: it is never part of speech or of a path. */
internal const val SEPARATOR: Byte = 0x1F

internal fun List<String>.joined(): ByteArray = joinToString(Char(SEPARATOR.toInt()).toString()).toByteArray()

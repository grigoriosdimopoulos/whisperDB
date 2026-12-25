package com.whisperlm.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.CrashGuard
import com.whisperlm.app.core.CrashGuard.Work
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class CrashGuardTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Every start of the app has a new guard. */
    private val guard get() = CrashGuard(context)

    private fun appEnds(reason: Int, process: String = context.packageName) {
        val info = ApplicationExitInfoBuilder.newBuilder().setProcessName(process).setReason(reason).setTimestamp(System.currentTimeMillis()).build()
        shadowOf(context.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(info)
    }

    @Test fun countsHowOftenTheAppDiedOfTheSameThing() {
        assertEquals(0, guard.begin(Work.Listening, "7"))
        appEnds(ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals(1, guard.begin(Work.Listening, "7"))
        appEnds(ApplicationExitInfo.REASON_LOW_MEMORY)
        assertEquals(2, guard.begin(Work.Listening, "7"))
        // Something else has nothing to do with it.
        assertEquals(0, guard.begin(Work.Waking, "7"))
        assertEquals(0, guard.begin(Work.Listening, "8"))
    }

    @Test fun whatEndedInPeaceIsForgotten() {
        guard.begin(Work.Listening, "7")
        appEnds(ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals(1, guard.begin(Work.Listening, "7"))
        guard.end(Work.Listening)
        assertEquals(0, guard.begin(Work.Listening, "7"))
    }

    @Test fun closingTheAppIsNoCrash() {
        guard.begin(Work.Waking, "a.gguf")
        appEnds(ApplicationExitInfo.REASON_USER_REQUESTED)
        // The test of the graphics processor has a process of its own.
        appEnds(ApplicationExitInfo.REASON_CRASH_NATIVE, "${context.packageName}:gpu")
        assertEquals(0, guard.begin(Work.Waking, "a.gguf"))
    }
}

package com.whisperlm.app.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.ui.screens.dialogue.LeaveWhenMissing
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** When the screen of a conversation is left without anybody asking for it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LeavingTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var missing by mutableStateOf(false)
    private var left = 0

    @Test fun aSlowDatabaseIsNoDeletedConversation() {
        rule.setContent { LeaveWhenMissing(missing) { left++ } }
        rule.mainClock.advanceTimeBy(60_000)
        rule.waitForIdle()
        assertEquals(0, left)
        missing = true
        rule.waitForIdle()
        assertEquals(1, left)
    }

    @Test fun nobodyLeavesBeforeHavingArrived() {
        val entry = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        rule.runOnUiThread { entry.lifecycle.currentState = Lifecycle.State.STARTED }
        missing = true
        rule.setContent { CompositionLocalProvider(LocalLifecycleOwner provides entry) { LeaveWhenMissing(missing) { left++ } } }
        rule.waitForIdle()
        assertEquals(0, left)
        rule.runOnUiThread { entry.lifecycle.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()
        assertEquals(1, left)
    }
}

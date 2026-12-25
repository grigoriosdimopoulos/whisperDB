package com.whisperlm.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.ui.components.*
import com.whisperlm.app.ui.navigation.AxonBar
import com.whisperlm.app.ui.navigation.BarSignals
import com.whisperlm.app.ui.navigation.Tab
import com.whisperlm.app.ui.theme.Ink
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-420dpi")
class GalleryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun components() {
        rule.mainClock.autoAdvance = false
        var tick = 0
        rule.setContent {
            Shots.Stage("b2", dim = 0.45f) {
                Column(Modifier.fillMaxWidth().padding(top = 30.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    HearingCell({ 0.62f + 0.3f * sin(tick * 0.3f) }, CellMood.Hearing, Modifier.size(300.dp))
                    VoiceTrace({ tick++; abs(sin(tick * 0.13f)) * abs(sin(tick * 0.037f)) }, true, Modifier.fillMaxWidth().height(54.dp))
                    Row {
                        HearingCell({ 0f }, CellMood.Rest, Modifier.size(180.dp))
                        HearingCell({ 0f }, CellMood.Paused, Modifier.size(180.dp))
                    }
                    ThinkingNet(Modifier.size(92.dp, 54.dp))
                    AxonBar(Tab.Oracle, {}, BarSignals(thinking = true, processing = 0.6f))
                    AxonBar(Tab.Dialogues, {}, BarSignals(recording = true, level = { 0.7f }))
                }
            }
        }
        rule.mainClock.advanceTimeBy(6_000)
        Shots.take(rule, "gallery2")
    }
}

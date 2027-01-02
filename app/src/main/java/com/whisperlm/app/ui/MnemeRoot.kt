package com.whisperlm.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.ui.brain.Brain
import com.whisperlm.app.ui.brain.BrainBackground
import com.whisperlm.app.ui.brain.LocalBrain
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.Haptics
import com.whisperlm.app.ui.components.LocalHaptics
import com.whisperlm.app.ui.components.LocalMessages
import com.whisperlm.app.ui.components.MessageHost
import com.whisperlm.app.ui.components.Messages
import com.whisperlm.app.ui.components.touchesBrain
import com.whisperlm.app.ui.navigation.Shell
import com.whisperlm.app.ui.screens.initiation.InitiationScreen
import com.whisperlm.app.ui.theme.Ink

/** Said to whoever is somewhere else, about a model with which something went wrong. */
const val SEE_WORKSHOP = "Ο λόγος γράφει στο Ἐργαστήριον."

/** The whole app: the brain, and what floats in front of it. */
@Composable
fun MnemeRoot(model: RootModel) {
    val settings = model.preferences.collectAsStateWithLifecycle().value ?: return
    val view = LocalView.current
    val brain = remember { Brain() }
    val messages = remember { Messages() }
    val haptics = remember(view, settings.haptics) { Haptics(view, settings.haptics) }

    // The opening is for a fresh start, not for coming back.
    var fresh by rememberSaveable { mutableStateOf(true) }
    val curtain = remember { Curtain(open = !fresh || !settings.onboarded) }
    val flight = remember { Animatable(if (curtain.open) 1f else 0f) }
    LaunchedEffect(Unit) { fresh = false }

    LaunchedEffect(model) { model.level.collect { brain.voice = it } }
    LaunchedEffect(model) { model.graphicsBusy.collect { brain.sharing = it } }
    LaunchedEffect(model) {
        model.saved.collect {
            brain.spark(9)
            messages.show("Η ανάμνηση κρατήθηκε", Glyphs.Check)
        }
    }
    LaunchedEffect(model) {
        model.understood.collect {
            val words = it.speakers.isNotEmpty()
            if (words) brain.spark(9)
            messages.show(if (words) "Έτοιμη: ${it.title}" else "Δεν ξεχώρισα λόγια: ${it.title}", Glyphs.Dialogues)
        }
    }
    LaunchedEffect(model) {
        model.recovered.collect { messages.show("Το ${Recommended.title(it)} δουλεύει τώρα" + if (it.active) " και είναι σε χρήση" else "", Glyphs.Ear) }
    }
    // Whoever is still on their way into the app looks at the reason already, and has not heard of a workshop.
    val reason = { if (model.preferences.value?.onboarded == true) ". $SEE_WORKSHOP" else "" }
    LaunchedEffect(model) {
        model.opened.collect { messages.show(it.inWords() + if (it.fine) "" else reason(), Glyphs.Mind) }
    }
    // Only to somebody who is looking. Otherwise the next news would have taken its place when they come back.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.missed.collect { messages.show(it + reason(), Glyphs.Import) } }
    }
    // Every step out of the initiation and into the app is an arrival.
    LaunchedEffect(settings.onboarded) { if (curtain.open) brain.arrive() }

    BoxWithConstraints(Modifier.fillMaxSize().background(Ink.Void).touchesBrain(brain)) {
        val wide = maxWidth >= 600.dp
        val frame = remember(wide) { Frame(wide) }
        CompositionLocalProvider(
            LocalBrain provides brain, LocalHaptics provides haptics, LocalMessages provides messages, LocalFrame provides frame, LocalCurtain provides curtain,
            LocalContentColor provides Ink.Text,
        ) {
            BrainBackground(brain, settings.brain)
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    val t = flight.value
                    alpha = ((t - 0.15f) / 0.6f).coerceIn(0f, 1f)
                    scaleX = 1.10f - 0.10f * t
                    scaleY = scaleX
                },
            ) {
                AnimatedContent(
                    settings.onboarded,
                    transitionSpec = { (fadeIn(tween(700, 300)) + scaleIn(tween(1_000, easing = Glide), 0.8f)) togetherWith (fadeOut(tween(400)) + scaleOut(tween(800), 1.5f)) },
                    label = "stage",
                ) { onboarded -> if (onboarded) Shell(model, wide) else InitiationScreen(hiltViewModel(), hiltViewModel()) }
            }
            // The clock of the phone stays readable above whatever moves under it.
            val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            Box(Modifier.fillMaxWidth().height(top + 6.dp).background(Brush.verticalGradient(listOf(Ink.Void.copy(alpha = 0.75f), Ink.Void.copy(alpha = 0f)))))
            if (!curtain.lifted) Opening(curtain, flight)
            MessageHost(messages, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 20.dp, vertical = 10.dp))
        }
    }
}

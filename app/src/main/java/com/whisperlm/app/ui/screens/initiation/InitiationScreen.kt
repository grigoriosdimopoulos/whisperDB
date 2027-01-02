package com.whisperlm.app.ui.screens.initiation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ui.ScreenEdge
import com.whisperlm.app.ui.brain.BrainMood
import com.whisperlm.app.ui.brain.LocalBrain
import com.whisperlm.app.ui.brain.Region
import com.whisperlm.app.ui.components.AxonProgress
import com.whisperlm.app.ui.components.ButtonStyle
import com.whisperlm.app.ui.components.Epigraph
import com.whisperlm.app.ui.components.EpigraphView
import com.whisperlm.app.ui.components.Glass
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.InkField
import com.whisperlm.app.ui.components.Inscription
import com.whisperlm.app.ui.components.LocalHaptics
import com.whisperlm.app.ui.components.SettingRow
import com.whisperlm.app.ui.components.fadingEdges
import com.whisperlm.app.ui.screens.hearing.MicrophoneSheet
import com.whisperlm.app.ui.screens.hearing.mayHear
import com.whisperlm.app.ui.screens.oracle.Arriving
import com.whisperlm.app.ui.screens.self.Thread
import com.whisperlm.app.ui.screens.workshop.EngineCard
import com.whisperlm.app.ui.screens.workshop.Heading
import com.whisperlm.app.ui.screens.workshop.ImportCard
import com.whisperlm.app.ui.screens.workshop.ModelActions
import com.whisperlm.app.ui.screens.workshop.ModelSection
import com.whisperlm.app.ui.screens.workshop.WorkshopModel
import com.whisperlm.app.ui.screens.workshop.WorkshopState
import com.whisperlm.app.ui.screens.workshop.rememberModelActions
import com.whisperlm.app.ui.theme.Ink

/** What the phone allows the app to do. */
data class Allowed(val microphone: Boolean, val notifications: Boolean)

private fun Context.allowed() = Allowed(
    mayHear(), Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
)

class InitiationActions(
    val saveName: (String) -> Unit = {},
    val askMicrophone: () -> Unit = {},
    val askNotifications: () -> Unit = {},
    val cancelImport: () -> Unit = {},
    val dismissImport: () -> Unit = {},
    val readImport: () -> Unit = {},
    val finish: () -> Unit = {},
)

/** The first visit: who are you, what can I hear and think with, what may I do. */
@Composable
fun InitiationScreen(model: InitiationModel, workshop: WorkshopModel) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(context.allowed()) }
    var refused by remember { mutableStateOf(false) }
    // The person may come back from the settings of the phone.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = context.allowed() }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = context.allowed()
        refused = !it
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = context.allowed() }

    val state = WorkshopState(
        workshop.models.collectAsStateWithLifecycle().value, workshop.importing.collectAsStateWithLifecycle().value,
        engine = workshop.engine.collectAsStateWithLifecycle().value, testingGpu = workshop.testingGpu.collectAsStateWithLifecycle().value,
        notes = workshop.notes.collectAsStateWithLifecycle().value, trying = workshop.trying.collectAsStateWithLifecycle().value,
        troubles = workshop.troubles.collectAsStateWithLifecycle().value, paces = workshop.paces.collectAsStateWithLifecycle().value,
        waiting = workshop.waiting.collectAsStateWithLifecycle().value, hurts = workshop.hurts.collectAsStateWithLifecycle().value,
    )
    val actions = remember(model, workshop) {
        InitiationActions(
            saveName = model::saveName,
            askMicrophone = { microphone.launch(Manifest.permission.RECORD_AUDIO) },
            askNotifications = { if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS) },
            cancelImport = workshop::cancelImport,
            dismissImport = workshop::dismissImport,
            readImport = workshop::readImport,
            finish = model::finish,
        )
    }
    var step by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(step > 0) { step-- }
    InitiationContent(
        step, { step = it }, model.name.collectAsStateWithLifecycle().value, state, rememberModelActions(workshop::add, workshop::activate, workshop::delete), allowed, actions,
    )
    if (refused) MicrophoneSheet({ refused = false }, context)
}

private const val STEPS = 4

@Composable
fun InitiationContent(step: Int, go: (Int) -> Unit, knownName: String?, workshop: WorkshopState, models: ModelActions, allowed: Allowed, actions: InitiationActions) {
    val brain = LocalBrain.current
    val haptics = LocalHaptics.current
    BrainMood(
        when (step) {
            0 -> Region.Hippocampus
            1 -> Region.Self
            2 -> Region.Prefrontal
            else -> Region.Auditory
        },
        dim = if (step == 0) 0.12f else if (step == 2) 0.50f else 0.32f, activity = if (step == 0) 0.25f else 0.12f,
    )
    fun next() {
        haptics.click()
        brain.spark(5)
        if (step == STEPS - 1) actions.finish() else go(step + 1)
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(horizontal = ScreenEdge), horizontalAlignment = Alignment.CenterHorizontally) {
        AxonProgress(step / (STEPS - 1f), Modifier.widthIn(max = 420.dp).padding(horizontal = 26.dp, vertical = 14.dp), thickness = 4.dp)
        // Every step lies deeper in the brain than the one before.
        AnimatedContent(
            step, Modifier.weight(1f).widthIn(max = 640.dp),
            transitionSpec = {
                val deeper = targetState > initialState
                (fadeIn(tween(420, 140)) + scaleIn(tween(620), if (deeper) 0.82f else 1.2f)) togetherWith (fadeOut(tween(280)) + scaleOut(tween(560), if (deeper) 1.22f else 0.82f))
            },
            label = "step",
        ) { shown ->
            when (shown) {
                0 -> Welcome(::next)
                1 -> Name(knownName, actions.saveName, ::next)
                2 -> Senses(workshop, models, actions, ::next)
                else -> Permissions(allowed, actions, ::next)
            }
        }
    }
}

/** A step: its content in the middle if there is room, and what to do next at the bottom. */
@Composable
private fun Step(next: String, onNext: () -> Unit, later: String? = null, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.weight(1f).fillMaxWidth().fadingEdges(top = 10.dp, bottom = 28.dp).verticalScroll(rememberScrollState()).padding(top = 10.dp, bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center, content = content,
        )
        Row(Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(bottom = 18.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (later != null) InkButton(later, onNext, Modifier.weight(1f), style = ButtonStyle.Quiet) else InkButton(next, onNext, Modifier.weight(1f), icon = icon)
        }
    }
}

@Composable
private fun Welcome(next: () -> Unit) = Step("Ας αρχίσουμε", next, icon = Glyphs.Spark) {
    Inscription("ΜΝΗΜΗ", 50.dp, description = "Μνήμη", drawMillis = 1_900, delayMillis = 350)
    EpigraphView(Epigraph.Plato, Modifier.widthIn(max = 420.dp).padding(top = 14.dp, start = 8.dp, end = 8.dp), delayMillis = 1_500)
    Spacer(Modifier.height(38.dp))
    Arriving(2_400) { Promise(Glyphs.Ear, "Ακούω τις συζητήσεις σου και τις γράφω", Ink.Teal) }
    Arriving(2_600) { Promise(Glyphs.People, "Ξεχωρίζω ποιος μιλά", Ink.Violet) }
    Arriving(2_800) { Promise(Glyphs.Oracle, "Θυμάμαι, και με ρωτάς ό,τι θέλεις", Ink.Gold) }
    Arriving(3_000) { Promise(Glyphs.Eye, "Τίποτα δεν φεύγει από αυτό το κινητό", Ink.Coral) }
}

@Composable
private fun Promise(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, color: androidx.compose.ui.graphics.Color) {
    Row(Modifier.widthIn(max = 380.dp).fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(25.dp), tint = color)
        Text(text, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge, color = Ink.Text)
    }
}

@Composable
private fun Title(inscription: String, text: String, caption: String) {
    Inscription(inscription, 25.dp, drawMillis = 900, delayMillis = 220)
    Text(text, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleLarge, color = Ink.Text, textAlign = TextAlign.Center)
    Text(caption, Modifier.padding(top = 5.dp, start = 12.dp, end = 12.dp).widthIn(max = 420.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Soft, textAlign = TextAlign.Center)
}

@Composable
private fun Name(known: String?, save: (String) -> Unit, next: () -> Unit) {
    var typed by rememberSaveable { mutableStateOf<String?>(null) }
    val name = typed ?: known.orEmpty()
    val focus = LocalFocusManager.current
    fun done() {
        focus.clearFocus()
        save(name.trim())
        next()
    }
    Step("Χαίρω πολύ", ::done, if (name.isBlank()) "Αργότερα" else null) {
        Title("ΤΙΣ ΕΙ", "Πώς σε λένε;", "Έτσι θα ξέρω ποιος είσαι όταν ακούω τη φωνή σου, και πώς να σου μιλάω.")
        InkField(
            name, { typed = it }, "Το όνομά σου", Modifier.padding(top = 24.dp).widthIn(max = 420.dp).fillMaxWidth(),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { if (name.isNotBlank()) done() },
        )
    }
}

@Composable
private fun Senses(state: WorkshopState, models: ModelActions, actions: InitiationActions, next: () -> Unit) {
    val own = state.models.orEmpty()
    val complete = ModelKind.entries.all { kind -> own.any { it.kind == kind } }
    val copying = state.importing?.copying == true
    Step("Συνέχεια", next, if (complete || copying) null else "Αργότερα") {
        Title(
            "ΑΚΟΗ ΚΑΙ ΝΟΥΣ", "Δύο μοντέλα, μία φορά",
            "Για να μη χρειάζομαι ποτέ διαδίκτυο, τα κατεβάζει ο περιηγητής σου και μου τα δίνεις ως αρχεία. Μπορείς να διαλέξεις και τα δύο μαζί.",
        )
        // Under which heading a file was asked for last: there the person looks for what becomes of it.
        var asked by rememberSaveable { mutableStateOf<ModelKind?>(null) }
        fun from(kind: ModelKind) = models.picking { asked = kind; models.pick() }
        @Composable fun News(within: ModelKind?) {
            if (asked == within) ImportCard(state, actions.cancelImport, actions.dismissImport, models.pick, within, read = actions.readImport)
        }
        Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            News(null)
            Heading(Glyphs.Ear, "Ἀκοή", "Το μοντέλο που γράφει όσα ακούω", Ink.Teal)
            ModelSection(ModelKind.Speech, own, state.coming, from(ModelKind.Speech), notes = state.notes, trying = state.trying) { News(ModelKind.Speech) }
            Heading(Glyphs.Mind, "Νοῦς", "Το μοντέλο που σκέφτεται και απαντά")
            EngineCard(state, inRows = true)
            ModelSection(
                ModelKind.Chat, own, state.coming, from(ModelKind.Chat), engine = state.engine, troubles = state.troubles, paces = state.paces, waiting = state.waiting, hurts = state.hurts,
            ) { News(ModelKind.Chat) }
        }
    }
}

@Composable
private fun Permissions(allowed: Allowed, actions: InitiationActions, next: () -> Unit) = Step("Ξύπνα, Μνήμη", next, icon = Glyphs.Bolt) {
    Title("ΑΚΟΥΕ", "Μόνο όταν το ζητήσεις", "Ηχογραφώ μόνο αφού με αγγίξεις, και όσο ακούω το βλέπεις πάντα στις ειδοποιήσεις.")
    Glass(Modifier.padding(top = 24.dp).widthIn(max = 460.dp).fillMaxWidth()) {
        Column(Modifier.padding(vertical = 4.dp)) {
            Permission(Glyphs.Mic, "Μικρόφωνο", "Για να ακούω τις συνομιλίες", allowed.microphone, actions.askMicrophone)
            Thread()
            Permission(Glyphs.Info, "Ειδοποιήσεις", "Για να σταματάς την ηχογράφηση από παντού", allowed.notifications, actions.askNotifications)
        }
    }
}

@Composable
private fun Permission(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, caption: String, given: Boolean, ask: () -> Unit) {
    SettingRow(icon, title, caption, color = if (given) Ink.Gold else Ink.Soft, onClick = if (given) null else ask) {
        if (given) Icon(Glyphs.Check, "Δόθηκε", Modifier.size(24.dp), tint = Ink.Gold) else Text("Επίτρεψε", style = MaterialTheme.typography.labelLarge, color = Ink.Gold)
    }
}

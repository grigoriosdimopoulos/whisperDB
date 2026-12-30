package com.whisperlm.app.ui.screens.hearing

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whisperlm.app.ml.models.Ear
import com.whisperlm.app.processing.ImportState
import com.whisperlm.app.processing.Progress
import com.whisperlm.app.processing.RecordingState
import com.whisperlm.app.processing.Stage
import com.whisperlm.app.ui.brain.BrainMood
import com.whisperlm.app.ui.brain.LocalBrain
import com.whisperlm.app.ui.brain.Region
import com.whisperlm.app.ui.components.AxonProgress
import com.whisperlm.app.ui.components.ButtonStyle
import com.whisperlm.app.ui.components.CellMood
import com.whisperlm.app.ui.components.Engram
import com.whisperlm.app.ui.components.ForgetSheet
import com.whisperlm.app.ui.components.Format
import com.whisperlm.app.ui.components.Glass
import com.whisperlm.app.ui.components.GlyphButton
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.HearingCell
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.InkSheet
import com.whisperlm.app.ui.components.LocalHaptics
import com.whisperlm.app.ui.components.LocalMessages
import com.whisperlm.app.ui.components.SectionTitle
import com.whisperlm.app.ui.components.SheetTitle
import com.whisperlm.app.ui.components.VoiceTrace
import com.whisperlm.app.ui.components.touchable
import com.whisperlm.app.ui.components.lastOf
import com.whisperlm.app.ui.fadingAtBars
import com.whisperlm.app.ui.screenPadding
import com.whisperlm.app.ui.theme.BodyFont
import com.whisperlm.app.ui.theme.Ink

class HearingActions(
    val start: () -> Unit = {},
    val togglePause: () -> Unit = {},
    val stop: () -> Unit = {},
    val discard: () -> Unit = {},
    val import: () -> Unit = {},
    val dismissError: () -> Unit = {},
    val open: (Long) -> Unit = {},
    val openWorkshop: () -> Unit = {},
    val keepEar: () -> Unit = {},
)

@Composable
fun HearingScreen(model: HearingModel, open: (Long) -> Unit, openWorkshop: () -> Unit) {
    val context = LocalContext.current
    val messages = LocalMessages.current
    val brain = LocalBrain.current
    var refused by remember { mutableStateOf(false) }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (context.mayHear()) model.start() else refused = true
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) model.import(uris) }
    val actions = remember(model) {
        HearingActions(
            start = {
                if (context.mayHear()) {
                    model.start()
                } else {
                    permissions.launch(
                        buildList {
                            add(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                        }.toTypedArray(),
                    )
                }
            },
            togglePause = model::togglePause,
            stop = model::stop,
            discard = model::discard,
            // Voice recorders name their types in many ways; video files have sound too.
            import = { files.launch(arrayOf("audio/*", "video/*", "application/ogg")) },
            dismissError = model::dismissError,
            open = open,
            openWorkshop = openWorkshop,
            keepEar = model::keepEar,
        )
    }
    HearingContent(
        model.recording.collectAsStateWithLifecycle().value, model.importing.collectAsStateWithLifecycle().value,
        model.forming.collectAsStateWithLifecycle().value, model.ear.collectAsStateWithLifecycle().value, actions,
    )
    if (refused) MicrophoneSheet({ refused = false }, context)
}

fun Context.mayHear(): Boolean = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

@Composable
fun HearingContent(recording: RecordingState, importing: ImportState?, forming: List<Forming>, ear: Ear?, actions: HearingActions) {
    val active = recording as? RecordingState.Active
    val heard = lastOf(active)
    val hearing = active != null && !active.paused && !active.cutOff
    val cutOff = active != null && !active.paused && active.cutOff
    val brain = LocalBrain.current
    val haptics = LocalHaptics.current
    val level by rememberUpdatedState(active?.level ?: 0f)
    BrainMood(Region.Auditory, dim = if (active != null) 0.42f else 0.30f, activity = if (hearing) 0.35f else 0.1f)
    var forget by remember { mutableStateOf(false) }

    // On a short screen the cell makes room for the words and buttons below it.
    val edges = screenPadding(withBar = true)
    val below = (if (active != null) 332.dp else 236.dp) + if (cutOff) 124.dp else 0.dp
    val free = LocalWindowInfo.current.containerDpSize.height - edges.calculateTopPadding() - edges.calculateBottomPadding() - below
    val size by animateDpAsState(free.coerceIn(190.dp, if (active != null) 330.dp else 296.dp), spring(0.6f, 120f), label = "cell")

    Column(
        Modifier.fillMaxSize().fadingAtBars(withBar = true).verticalScroll(rememberScrollState()).padding(edges),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val doing = when {
            active == null -> "Κράτησε μια συνομιλία για πάντα"
            active.paused -> "Περιμένω να συνεχίσεις"
            active.cutOff -> "Δεν φτάνει ήχος"
            else -> "Ακούω και κρατάω"
        }
        SectionTitle("ΑΚΟΗ", doing)
        Spacer(Modifier.height(4.dp))
        Spacer(Modifier.weight(1f))

        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            HearingCell({ level }, if (active == null) CellMood.Rest else if (hearing) CellMood.Hearing else CellMood.Paused, Modifier.fillMaxSize())
            // The cell swells beyond this circle, so the circle must not cut it.
            Box(
                Modifier.fillMaxSize().clip(CircleShape).clickable(remember { MutableInteractionSource() }, null, role = Role.Button) {
                    haptics.confirm()
                    when {
                        active != null -> actions.stop()
                        recording !is RecordingState.Saving -> {
                            actions.dismissError()
                            actions.start()
                        }
                    }
                }.semantics { contentDescription = if (active != null) "Τέλος ηχογράφησης" else "Αρχή ηχογράφησης" },
            )
            AnimatedContent(active != null, transitionSpec = { (scaleIn(spring(0.5f, 400f)) + fadeIn()) togetherWith (scaleOut() + fadeOut()) }, label = "glyph") { on ->
                Icon(if (on) Glyphs.Stop else Glyphs.Mic, null, Modifier.size(38.dp), tint = Color.White)
            }
        }

        AnimatedContent(
            if (active != null) 1 else if (recording is RecordingState.Saving) 2 else 0, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "state",
        ) { shown ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                when (shown) {
                    1 -> {
                        Text(
                            Format.time(heard?.elapsedMs ?: 0), color = Ink.Text, fontFamily = BodyFont, fontWeight = FontWeight.Light, fontSize = 54.sp, lineHeight = 62.sp,
                            style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                        )
                        Text(
                            if (heard?.paused == true) "Σε παύση" else if (heard?.cutOff == true) "Τίποτα δεν ακούγεται" else "Ακούω…",
                            style = MaterialTheme.typography.bodyMedium, color = if (heard?.paused == true) Ink.Faint else Ink.Coral,
                        )
                    }
                    2 -> Text("Κρατάω την ανάμνηση…", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleLarge, color = Ink.PaleGold)
                    else -> {
                        Text("Άγγιξέ με για να ακούσω", style = MaterialTheme.typography.titleLarge, color = Ink.Text)
                        Text(
                            "Συνεχίζω και με κλειστή οθόνη. Τίποτα δεν φεύγει από το κινητό.", Modifier.padding(top = 4.dp).widthIn(max = 340.dp),
                            style = MaterialTheme.typography.bodyMedium, color = Ink.Soft, textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }

        AnimatedVisibility(active != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                VoiceTrace({ level }, active?.paused == false, Modifier.fillMaxWidth().widthIn(max = 560.dp).height(72.dp).padding(vertical = 8.dp))
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(30.dp), verticalAlignment = Alignment.CenterVertically) {
                    Control(Glyphs.Trash, "Λήθη", Ink.Coral) { forget = true }
                    Control(if (active?.paused == true) Glyphs.Play else Glyphs.Pause, if (active?.paused == true) "Συνέχεια" else "Παύση", Ink.Text, actions.togglePause)
                    Control(Glyphs.Check, "Τέλος", Ink.Gold, actions.stop)
                }
            }
        }

        AnimatedVisibility(active == null && recording !is RecordingState.Saving, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            InkButton("Από αρχείο ήχου", actions.import, Modifier.padding(top = 18.dp), icon = Glyphs.Import, style = ButtonStyle.Quiet)
        }
        Spacer(Modifier.weight(1f))
        Spacer(Modifier.height(16.dp))

        Column(Modifier.widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val problem = (recording as? RecordingState.Failed)?.reason ?: importing?.error
            val lastProblem = lastOf(problem)
            Appearing(problem != null) {
                Notice(Glyphs.Warning, lastProblem.orEmpty(), Ink.Coral) { GlyphButton(Glyphs.Close, "Κλείσιμο", actions.dismissError, tint = Ink.Faint) }
            }
            Appearing(cutOff) {
                Notice(Glyphs.Warning, "Το κινητό δεν μου δίνει ήχο. Μήπως γίνεται κλήση, κρατάει άλλη εφαρμογή το μικρόφωνο ή είναι κλειστό από τις γρήγορες ρυθμίσεις;", Ink.Coral)
            }
            val arriving = importing?.takeIf { it.error == null }
            val arrived = lastOf(arriving)
            Appearing(arriving != null) {
                Glass(Modifier.fillMaxWidth(), accent = Ink.Teal) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Φέρνω το αρχείο στη μνήμη", style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                        AxonProgress(arrived?.fraction ?: 0f, color = Ink.Teal, thickness = 5.dp)
                    }
                }
            }
            Appearing(ear == Ear.None) {
                Notice(
                    Glyphs.Ear, "Για να γράφω όσα ακούω χρειάζομαι ένα μοντέλο ακοής. Μέχρι τότε κρατάω τον ήχο.", Ink.Violet, actions.openWorkshop,
                ) { Icon(Glyphs.Next, null, Modifier.padding(end = 14.dp).size(18.dp), tint = Ink.Faint) }
            }
            Appearing(ear == Ear.Dull && active == null) {
                Notice(
                    Glyphs.Ear, "Υπάρχει πολύ καλύτερη ακοή για τα ελληνικά: καταλαβαίνει και όποιον μιλάει από μακριά. Άγγιξε εδώ για να μου τη δώσεις.", Ink.Teal, actions.openWorkshop,
                ) { GlyphButton(Glyphs.Close, "Όχι τώρα", actions.keepEar, tint = Ink.Faint) }
            }
            if (active == null) for (item in forming.take(3)) FormingCard(item) { actions.open(item.dialogue.id) }
        }
    }

    if (forget) {
        ForgetSheet("Να ξεχαστεί ό,τι άκουσα τώρα;", "Η ηχογράφηση θα σταματήσει και δεν θα μπορεί να επιστρέψει.", { forget = false }, onForget = actions.discard)
    }
}

@Composable
private fun ColumnScope.Appearing(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(visible, enter = fadeIn() + expandVertically(spring(0.8f, 300f)), exit = fadeOut() + shrinkVertically()) { content() }
}

@Composable
private fun Control(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, color: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        GlyphButton(icon, label, onClick, tint = color, size = 58.dp, glyphSize = 25.dp, framed = true)
        Text(label, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelMedium, color = Ink.Soft)
    }
}

/** A line of news with something to do about it. */
@Composable
fun Notice(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    color: Color,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    Glass(Modifier.fillMaxWidth(), accent = color) {
        Row(
            Modifier.then(if (onClick != null) Modifier.touchable(RoundedCornerShape(24.dp), onClick = onClick) else Modifier).padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(24.dp), tint = color)
            Text(text, Modifier.weight(1f).padding(horizontal = 13.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
            trailing()
        }
    }
}

@Composable
private fun FormingCard(item: Forming, onClick: () -> Unit) {
    val progress = item.progress
    Glass(Modifier.fillMaxWidth()) {
        Row(Modifier.touchable(RoundedCornerShape(24.dp), onClick = onClick).padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Engram(item.dialogue.waveform, listOf(Ink.Teal, Ink.Violet), 46.dp, progress = { progress?.overall ?: 0f })
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text(item.dialogue.title, style = MaterialTheme.typography.titleSmall, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(progress.describe(), style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
                if (progress != null && progress.stage != Stage.NeedsModel && progress.stage != Stage.Queued) AxonProgress(progress.overall, Modifier.padding(top = 2.dp), Ink.Teal, 4.dp)
            }
        }
    }
}

/** Where a recording is on its way to becoming a memory. */
fun Progress?.describe(): String = when (this?.stage) {
    null -> "Περιμένει"
    Stage.Queued -> "Περιμένει τη σειρά της"
    Stage.NeedsModel -> "Περιμένει μοντέλο ακοής"
    Stage.Voices -> "Ξεχωρίζω τις φωνές… ${(fraction * 100).toInt()}%"
    Stage.Words -> if (trying) "Δοκιμάζω το μοντέλο ακοής…" else "${
        when {
            judging -> "Ο νους κρίνει τα αμφίβολα"
            along != null -> "Ακούει και το $along"
            again -> "Την ακούω ξανά, ολόκληρη"
            else -> "Γράφω όσα ειπώθηκαν"
        }
    }… ${(fraction * 100).toInt()}%"
    Stage.Storing -> "Αποθηκεύω"
}

@Composable
fun MicrophoneSheet(onDismiss: () -> Unit, context: Context) {
    InkSheet(onDismiss) { close ->
        SheetTitle("Χρειάζομαι το μικρόφωνο", "Χωρίς την άδειά του δεν μπορώ να ακούσω. Άνοιξε τις ρυθμίσεις, πήγαινε στις «Άδειες» και επίτρεψε το μικρόφωνο.")
        InkButton(
            "Άνοιγμα ρυθμίσεων",
            {
                close {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            },
            Modifier.fillMaxWidth(), icon = Glyphs.Workshop,
        )
    }
}

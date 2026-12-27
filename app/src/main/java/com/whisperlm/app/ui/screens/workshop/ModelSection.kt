package com.whisperlm.app.ui.screens.workshop

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelImport
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.ui.components.AxonProgress
import com.whisperlm.app.ui.components.ButtonStyle
import com.whisperlm.app.ui.components.ForgetSheet
import com.whisperlm.app.ui.components.Glass
import com.whisperlm.app.ui.components.GlyphButton
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.LocalMessages
import com.whisperlm.app.ui.components.Messages
import com.whisperlm.app.ui.components.halo
import com.whisperlm.app.ui.components.membrane
import com.whisperlm.app.ui.components.rememberPulse
import com.whisperlm.app.ui.components.signalEdge
import com.whisperlm.app.ui.components.touchable
import com.whisperlm.app.ui.components.lastOf
import com.whisperlm.app.ui.theme.Ink

class ModelActions(
    val pick: () -> Unit = {},
    val download: (Recommended) -> Unit = {},
    val activate: (ModelFile) -> Unit = {},
    val delete: (ModelFile) -> Unit = {},
)

/** The file picker and the way to the browser, for every place where models are chosen. */
@Composable
fun rememberModelActions(add: (List<Uri>) -> Unit, activate: (ModelFile) -> Unit, delete: (ModelFile) -> Unit): ModelActions {
    val context = LocalContext.current
    val messages = LocalMessages.current
    // Model files have no type of their own that every phone knows.
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) add(it) }
    return remember(context, messages) {
        ModelActions({ files.launch(arrayOf("*/*")) }, { openInBrowser(context, it, messages) }, activate, delete)
    }
}

private fun openInBrowser(context: Context, model: Recommended, messages: Messages) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(model.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(model.title, model.url))
        messages.show("Δεν βρήκα περιηγητή. Αντέγραψα τον σύνδεσμο.", Glyphs.Copy)
    }
}

/**
 * One sense of the app: the models it has, the one in use, and how to get another.
 *
 * @param dull there is something much better than the one in use, which is worth saying
 */
@Composable
fun ModelSection(kind: ModelKind, models: List<ModelFile>, busy: Boolean, actions: ModelActions, dull: Boolean = false) {
    val own = models.filter { it.kind == kind }
    val color = if (kind == ModelKind.Speech) Ink.Teal else Ink.Gold
    var forget by remember { mutableStateOf<ModelFile?>(null) }
    var open by rememberSaveable { mutableStateOf(false) }
    // After a visit to the browser the next step lights up.
    var visited by rememberSaveable { mutableStateOf(false) }
    val showAll = open || own.isEmpty() || dull

    Glass(Modifier.fillMaxWidth(), accent = if (own.any { it.active }) color else Color.White) {
        Column(Modifier.padding(vertical = 8.dp).animateContentSize(spring(0.9f, 400f))) {
            for (model in own) ModelRow(model, color, { actions.activate(model) }, { forget = model })
            if (own.isEmpty()) {
                Text(
                    if (kind == ModelKind.Speech) "Δεν έχω ακόμα ακοή. Χρειάζομαι ένα μοντέλο ακοής για να γράφω όσα ακούω." else "Δεν έχω ακόμα νου. Χρειάζομαι ένα μοντέλο συνομιλίας (αρχείο .gguf) για να απαντώ.",
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Text,
                )
            }
            AnimatedVisibility(showAll, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Column {
                    if (dull) {
                        Text(
                            "Αυτό το μοντέλο χάνει λόγια που λέγονται από μακριά και γράφει λέξεις που δεν υπάρχουν. Το Cohere Transcribe 2 ακούει πολύ καλύτερα, και ψάχνει κάθε λέξη στο λεξικό.",
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Text,
                        )
                    }
                    Step(1, "Κατέβασε ένα με τον περιηγητή", color)
                    for (option in Recommended.of(kind)) {
                        if (own.any { it.name == option.fileName }) continue
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 6.dp).touchable(RoundedCornerShape(18.dp), "Άνοιγμα στον περιηγητή", glow = color) {
                                visited = true
                                actions.download(option)
                            }.padding(start = 34.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("${option.title} · ${option.size}", style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                                Text(option.why, style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
                            }
                            Icon(Glyphs.Down, null, Modifier.padding(start = 10.dp).size(20.dp), tint = color)
                        }
                    }
                    Step(2, "Γύρνα εδώ και διάλεξε το αρχείο", color)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (showAll) {
                    val lit = visited && (own.isEmpty() || dull) && !busy
                    val phase = rememberPulse(2_600)
                    InkButton(
                        "Επιλογή αρχείου", actions.pick, Modifier.weight(1f).then(if (lit) Modifier.signalEdge(color, 30.dp, phase) else Modifier), icon = Glyphs.Import, enabled = !busy,
                        style = if (own.isEmpty() || dull) ButtonStyle.Signal else ButtonStyle.Quiet,
                    )
                } else {
                    InkButton("Άλλο μοντέλο", { open = true }, Modifier.weight(1f), icon = Glyphs.Plus, style = ButtonStyle.Quiet)
                }
            }
        }
    }
    forget?.let { model ->
        ForgetSheet("Να διαγραφεί το «${model.name}»;", "Θα ελευθερωθούν ${ModelStore.gigabytes(model.sizeBytes)}. Μπορείς να το ξαναφέρεις από το αρχείο του.", { forget = null }) { actions.delete(model) }
    }
}

@Composable
private fun Step(number: Int, text: String, color: Color) {
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        // Greek numerals: α΄, β΄
        Text(if (number == 1) "α΄" else "β΄", Modifier.padding(end = 10.dp), style = MaterialTheme.typography.titleSmall, color = color)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink.Soft)
    }
}

@Composable
private fun ModelRow(model: ModelFile, color: Color, onChoose: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp).touchable(RoundedCornerShape(18.dp), "Χρήση αυτού του μοντέλου", role = Role.RadioButton, glow = color, onClick = onChoose)
            .padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LivingDot(model.active, color)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(model.name.removeSuffix(".gguf").removeSuffix(".bin"), style = MaterialTheme.typography.titleSmall, color = if (model.active) Ink.Text else Ink.Soft, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(ModelStore.gigabytes(model.sizeBytes) + if (model.active) " · σε χρήση" else "", style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
        }
        GlyphButton(Glyphs.Trash, "Διαγραφή", onDelete, tint = Ink.Faint, glyphSize = 19.dp)
    }
}

/** A cell that is awake or asleep. */
@Composable
private fun LivingDot(on: Boolean, color: Color) {
    val t by animateFloatAsState(if (on) 1f else 0f, spring(0.5f, 300f), label = "dot")
    val pulse = rememberPulse(5_000)
    val path = remember { Path() }
    Canvas(Modifier.size(30.dp)) {
        val r = 8.dp.toPx()
        halo(center, r * 2f, color.copy(alpha = 0.55f * t.coerceIn(0f, 1f)))
        path.membrane(center, r, 0.06f, pulse(), 0.4f)
        drawPath(path, color.copy(alpha = 0.08f + 0.17f * t.coerceIn(0f, 1f)))
        drawPath(path, color.copy(alpha = 0.40f + 0.60f * t.coerceIn(0f, 1f)), style = Stroke(1.6.dp.toPx()))
        drawCircle(color, r * 0.42f * t.coerceAtLeast(0f), center)
    }
}

/** A file on its way in, and then how it ended. */
@Composable
fun ImportCard(state: ModelImport?, cancel: () -> Unit, dismiss: () -> Unit) {
    val last = lastOf(state)
    AnimatedVisibility(state != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        val shown = last ?: return@AnimatedVisibility
        Glass(Modifier.fillMaxWidth(), accent = if (shown.error != null) Ink.Coral else Ink.Gold) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (shown.error != null) {
                        Text(shown.error, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                    } else if (shown.arrived) {
                        Text("Αντιγράφηκε", style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                        Text("Το αρχείο στις «Λήψεις» δεν χρειάζεται πια. Μπορείς να το σβήσεις για να ελευθερωθεί χώρος.", style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
                    } else {
                        Text("Αντιγράφω το μοντέλο… ${(shown.fraction * 100).toInt()}%", style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                        AxonProgress(shown.fraction, thickness = 5.dp)
                    }
                }
                GlyphButton(Glyphs.Close, if (shown.copying) "Ακύρωση" else "Κλείσιμο", if (shown.copying) cancel else dismiss, tint = Ink.Faint)
            }
        }
    }
}

/** What a section is about, in ancient letters, with a line in today's. */
@Composable
fun Heading(icon: ImageVector, title: String, caption: String, color: Color = Ink.PaleGold) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 12.dp, bottom = 1.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(25.dp), tint = color)
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = color)
            Text(caption, style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
        }
    }
}

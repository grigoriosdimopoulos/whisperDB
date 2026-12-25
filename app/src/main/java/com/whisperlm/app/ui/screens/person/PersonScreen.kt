package com.whisperlm.app.ui.screens.person

import android.Manifest
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.Person
import com.whisperlm.app.processing.LearningState
import com.whisperlm.app.ui.brain.BrainMood
import com.whisperlm.app.ui.brain.Region
import com.whisperlm.app.ui.components.ButtonStyle
import com.whisperlm.app.ui.components.Engram
import com.whisperlm.app.ui.components.Face
import com.whisperlm.app.ui.components.ForgetSheet
import com.whisperlm.app.ui.components.Format
import com.whisperlm.app.ui.components.Glass
import com.whisperlm.app.ui.components.GlyphButton
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.InkSheet
import com.whisperlm.app.ui.components.LocalMessages
import com.whisperlm.app.ui.components.SheetAction
import com.whisperlm.app.ui.components.SheetTitle
import com.whisperlm.app.ui.components.touchable
import com.whisperlm.app.ui.navigation.fliesAs
import com.whisperlm.app.ui.fadingAtBars
import com.whisperlm.app.ui.screenPadding
import com.whisperlm.app.ui.screens.dialogues.colors
import com.whisperlm.app.ui.screens.hearing.MicrophoneSheet
import com.whisperlm.app.ui.screens.hearing.mayHear
import com.whisperlm.app.ui.screens.people.color
import com.whisperlm.app.ui.theme.Ink

class PersonActions(
    val back: () -> Unit = {},
    val save: (Person) -> Unit = {},
    val pickPhoto: () -> Unit = {},
    val removePhoto: () -> Unit = {},
    val learnVoice: () -> Unit = {},
    val finishLearning: () -> Unit = {},
    val stopLearning: () -> Unit = {},
    val forgetVoice: () -> Unit = {},
    val ask: () -> Unit = {},
    val forget: () -> Unit = {},
    val openDialogue: (Long) -> Unit = {},
)

@Composable
fun PersonScreen(model: PersonModel, back: () -> Unit, openDialogue: (Long) -> Unit, openOracle: () -> Unit) {
    val context = LocalContext.current
    val messages = LocalMessages.current
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) model.setPhoto(uri) { messages.show(it, Glyphs.Warning) }
    }
    val microphone = rememberMicrophone(model::learnVoice)
    val actions = remember(model) {
        PersonActions(
            back = back,
            save = model::save,
            pickPhoto = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            removePhoto = model::removePhoto,
            learnVoice = microphone,
            finishLearning = model::finishLearning,
            stopLearning = model::stopLearning,
            forgetVoice = model::forgetVoice,
            ask = {
                model.ask()
                openOracle()
            },
            forget = { model.forget(back) },
            openDialogue = openDialogue,
        )
    }
    val person = model.person.collectAsStateWithLifecycle().value ?: return
    PersonContent(person, model.dialogues.collectAsStateWithLifecycle().value, model.learning.collectAsStateWithLifecycle().value, actions)
}

/** Does something with the microphone, after asking for it if necessary. */
@Composable
fun rememberMicrophone(action: () -> Unit): () -> Unit {
    val context = LocalContext.current
    var refused by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) action() else refused = true }
    if (refused) MicrophoneSheet({ refused = false }, context)
    return remember(action) { { if (context.mayHear()) action() else permission.launch(Manifest.permission.RECORD_AUDIO) } }
}

@Composable
fun PersonContent(person: Person, dialogues: List<Dialogue>, learning: LearningState, actions: PersonActions) {
    BrainMood(Region.Fusiform, dim = 0.48f, activity = 0.12f)
    var editing by remember { mutableStateOf(false) }
    var photo by remember { mutableStateOf(false) }
    var voice by remember { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().fadingAtBars(withBar = false).verticalScroll(rememberScrollState()).padding(screenPadding(withBar = false, extraTop = 6.dp)),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(Glyphs.Back, "Πίσω", actions.back)
            Spacer(Modifier.weight(1f))
            GlyphButton(Glyphs.Edit, "Επεξεργασία", { editing = true }, tint = Ink.Soft)
            if (!person.isSelf) GlyphButton(Glyphs.Trash, "Λήθη", { forgetting = true }, tint = Ink.Soft)
        }
        Box(Modifier.touchable(CircleShape, "Φωτογραφία", glow = person.color()) { if (person.photoPath == null) actions.pickPhoto() else photo = true }) {
            Face(person.name, person.photoPath, person.color(), 168.dp, Modifier.fliesAs("face ${person.id}"), alive = true)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(person.name, style = MaterialTheme.typography.headlineMedium, color = Ink.Text, textAlign = TextAlign.Center)
            val line = listOfNotNull(
                if (person.isSelf) "εσύ" else null, person.relation.takeIf { it.isNotBlank() }, person.age?.let { Format.count(it, "έτους", "ετών") },
            ).joinToString(" · ")
            if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium, color = Ink.Soft)
        }
        Row(Modifier.fillMaxWidth().widthIn(max = 560.dp).padding(vertical = 2.dp)) {
            Number(Format.number(person.dialogueCount.toLong()), if (person.dialogueCount == 1) "συνομιλία" else "συνομιλίες", Modifier.weight(1f))
            Number(shortLength(person.speechMs), "ομιλία", Modifier.weight(1f))
            Number(person.lastSeen?.let { Format.shortDay(it) } ?: "—", "τελευταία φορά", Modifier.weight(1f))
        }
        if (!person.isSelf && person.speechMs > 0) InkButton("Τι είπε τελευταία;", actions.ask, icon = Glyphs.Oracle)

        Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (person.notes.isNotBlank()) {
                Glass(Modifier.fillMaxWidth()) { Text(person.notes, Modifier.padding(17.dp), style = MaterialTheme.typography.bodyLarge, color = Ink.Text) }
            }
            VoiceCard(person) { voice = true }
            if (dialogues.isNotEmpty()) {
                Text("Σε αυτές τις συνομιλίες", Modifier.padding(start = 6.dp, top = 6.dp), style = MaterialTheme.typography.titleSmall, color = Ink.PaleGold)
                for (dialogue in dialogues.take(40)) {
                    Glass(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.touchable(RoundedCornerShape(24.dp)) { actions.openDialogue(dialogue.id) }.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Engram(dialogue.waveform, dialogue.speakers.colors(), 46.dp, Modifier.fliesAs("engram ${dialogue.id}"))
                            Spacer(Modifier.width(13.dp))
                            Column(Modifier.weight(1f)) {
                                Text(dialogue.title, style = MaterialTheme.typography.titleSmall, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${Format.shortDay(dialogue.recordedAt)} · μίλησε ${Format.length(dialogue.speakers.filter { it.personId == person.id }.sumOf { it.speechMs })}",
                                    style = MaterialTheme.typography.bodySmall, color = Ink.Soft,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (editing) PersonSheet(person, { editing = false }, actions.save)
    if (photo) {
        InkSheet({ photo = false }) { close ->
            SheetTitle("Φωτογραφία")
            Column {
                SheetAction(Glyphs.Photo, "Άλλη φωτογραφία", { close(actions.pickPhoto) })
                SheetAction(Glyphs.Trash, "Χωρίς φωτογραφία", { close(actions.removePhoto) }, color = Ink.Coral)
            }
        }
    }
    if (voice) VoiceSheet(person, learning, { voice = false }, actions.learnVoice, actions.finishLearning, actions.stopLearning, actions.forgetVoice)
    if (forgetting) {
        ForgetSheet("Να ξεχάσω «${person.name}»;", "Οι συνομιλίες μένουν, αλλά η φωνή του προσώπου δεν θα έχει πια όνομα.", { forgetting = false }, onForget = actions.forget)
    }
}

private fun shortLength(ms: Long): String = when {
    ms <= 0 -> "—"
    ms < 60_000 -> "${ms / 1000}″"
    ms < 3_600_000 -> "${ms / 60_000}′"
    else -> "${ms / 3_600_000}ω ${ms / 60_000 % 60}′"
}

@Composable
private fun Number(value: String, name: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleLarge, color = Ink.PaleGold, maxLines = 1)
        Text(name, style = MaterialTheme.typography.labelSmall, color = Ink.Soft, maxLines = 1)
    }
}

/** Whether we know how somebody sounds, and a way to teach it. */
@Composable
fun VoiceCard(person: Person, onClick: () -> Unit) {
    val known = person.sampleCount > 0
    Glass(Modifier.fillMaxWidth(), accent = if (known) Ink.Teal else Ink.Violet) {
        Row(Modifier.touchable(RoundedCornerShape(24.dp), onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Voice, null, Modifier.size(26.dp), tint = if (known) Ink.Teal else Ink.Violet)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(
                    if (known) (if (person.isSelf) "Ξέρω τη φωνή σου" else "Ξέρω αυτή τη φωνή") else (if (person.isSelf) "Μάθε μου τη φωνή σου" else "Δεν ξέρω ακόμα αυτή τη φωνή"),
                    style = MaterialTheme.typography.titleSmall, color = Ink.Text,
                )
                Text(
                    if (known) "Από ${Format.count(person.sampleCount, "δείγμα", "δείγματα")}. Την αναγνωρίζω στις συνομιλίες." else "Δεκατέσσερα δευτερόλεπτα αρκούν για να την αναγνωρίζω.",
                    style = MaterialTheme.typography.bodySmall, color = Ink.Soft,
                )
            }
            Icon(Glyphs.Next, null, Modifier.size(18.dp), tint = Ink.Faint)
        }
    }
}

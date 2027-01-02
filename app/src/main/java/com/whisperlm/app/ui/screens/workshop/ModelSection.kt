package com.whisperlm.app.ui.screens.workshop

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.widget.Toast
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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.whisperlm.app.core.settings.EarNote
import com.whisperlm.app.domain.Trial
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.llm.Tuning
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelImport
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.ml.models.damaged
import com.whisperlm.app.processing.Trying
import com.whisperlm.app.ui.components.AxonProgress
import com.whisperlm.app.ui.components.ButtonStyle
import com.whisperlm.app.ui.components.ForgetSheet
import com.whisperlm.app.ui.components.Format
import com.whisperlm.app.ui.components.Glass
import com.whisperlm.app.ui.components.GlyphButton
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.InkChip
import com.whisperlm.app.ui.components.InkSheet
import com.whisperlm.app.ui.components.LocalMessages
import com.whisperlm.app.ui.components.Messages
import com.whisperlm.app.ui.components.SettingSwitch
import com.whisperlm.app.ui.components.SheetAction
import com.whisperlm.app.ui.components.SheetTitle
import com.whisperlm.app.ui.components.halo
import com.whisperlm.app.ui.components.membrane
import com.whisperlm.app.ui.components.rememberPulse
import com.whisperlm.app.ui.components.signalEdge
import com.whisperlm.app.ui.components.touchable
import com.whisperlm.app.ui.components.lastOf
import com.whisperlm.app.ui.theme.Ink
import kotlinx.coroutines.delay

class ModelActions(
    val pick: () -> Unit = {},
    val download: (Recommended) -> Unit = {},
    val activate: (ModelFile) -> Unit = {},
    val delete: (ModelFile) -> Unit = {},
    /** Lets a hearing model listen to a recording whose words are known; null where that is not offered. */
    val tryOut: ((ModelFile) -> Unit)? = null,
    /** Lets a hearing model listen along with the one in use, or not any more, and gives the brain a say in it. */
    val listenAlong: ((ModelFile, Boolean) -> Unit)? = null,
    val judge: ((Boolean) -> Unit)? = null,
    /** Lets a chat model think about a question along with the one in use, or not any more. */
    val thinkAlong: ((ModelFile, Boolean) -> Unit)? = null,
) {
    /** The same, with another way to ask for a file. */
    fun picking(pick: () -> Unit) = ModelActions(pick, download, activate, delete, tryOut, listenAlong, judge, thinkAlong)
}

/**
 * The file picker and the way to the browser, for every place where models are chosen.
 *
 * @param add takes what has been chosen, and answers with what is to be said at once
 */
@Composable
fun rememberModelActions(
    add: (List<Uri>) -> String?, activate: (ModelFile) -> Unit, delete: (ModelFile) -> Unit, tryOut: ((ModelFile) -> Unit)? = null,
    listenAlong: ((ModelFile, Boolean) -> Unit)? = null, judge: ((Boolean) -> Unit)? = null, thinkAlong: ((ModelFile, Boolean) -> Unit)? = null,
): ModelActions {
    val context = LocalContext.current
    val messages = LocalMessages.current
    // Also when there is none among them: whoever believes to have chosen a file has to hear that it did not come.
    val files = rememberLauncherForActivityResult(remember { PickFromDownloads() }) { chosen -> add(chosen)?.let { messages.show(it, Glyphs.Import) } }
    return remember(context, messages) {
        var last = 0L
        val pick = {
            // A finger that comes down twice would open two lists, one on top of the other.
            val now = SystemClock.uptimeMillis()
            if (now - last > 1_000) {
                last = now
                // Model files have no type of their own that every phone knows.
                files.launch(arrayOf("*/*"))
                // The list belongs to the phone. This stands in front of it, for whoever would only mark a file and wait.
                Toast.makeText(context, "Πάτα μία φορά πάνω στο όνομα του αρχείου", Toast.LENGTH_LONG).show()
            }
        }
        ModelActions(pick, { openInBrowser(context, it, messages) }, activate, delete, tryOut, listenAlong, judge, thinkAlong)
    }
}

/**
 * The file picker of the phone, opened in the folder where browsers leave what they download.
 * A phone that does not know this folder opens the picker where it was the last time.
 */
internal class PickFromDownloads : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download"))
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
 * One sense of the app: the models it has, the one in use, and others that are worth trying.
 *
 * @param coming what the file is called that is being copied into the app just now, null when there is none
 * @param dull there is something much better than the one in use, which is worth saying
 * @param notes what this phone has found out about its hearing models, by the name of their file
 * @param trying the one that is being tried right now
 * @param occupied something else keeps the phone so busy that a trial has to wait
 * @param foreign the language that is spoken here is one that only Whisper knows: Whisper is offered first,
 *   and nothing is said about mistakes, which were counted in Greek
 * @param council the files of the models that listen or think along with the one in use, and for hearing [judges] whether the brain has a say
 * @param engine which of the minds is being opened now and how far it is; [troubles] what is wrong with one, and [paces] how fast each is on this phone, by the name of its file
 * @param waiting the file of the one that has been chosen and has to wait for its turn
 * @param hurts of which of the minds the file itself is damaged, and what to do about it: then it is offered once more
 * @param news what becomes of a file that was asked for here: it is said where the person is looking
 */
@Composable
fun ModelSection(
    kind: ModelKind, models: List<ModelFile>, coming: String?, actions: ModelActions, dull: Boolean = false, notes: Map<String, EarNote> = emptyMap(), trying: Trying? = null,
    occupied: Boolean = false, foreign: Boolean = false, council: Set<String> = emptySet(), judges: Boolean = false,
    engine: LlmState = LlmState.Asleep, troubles: Map<String, String> = emptyMap(), paces: Map<String, Tuning> = emptyMap(), waiting: String? = null,
    hurts: Map<String, String> = emptyMap(), news: @Composable () -> Unit = {},
) {
    val own = models.filter { it.kind == kind }
    val color = if (kind == ModelKind.Speech) Ink.Teal else Ink.Gold
    var forget by remember { mutableStateOf<ModelFile?>(null) }
    var wish by remember { mutableStateOf<Recommended?>(null) }
    var more by rememberSaveable { mutableStateOf(false) }
    // After a visit to the browser the next step lights up, until a file is here that was not here then.
    var before by rememberSaveable { mutableStateOf<String?>(null) }
    var wanted by rememberSaveable { mutableStateOf("") }
    val visited = before?.split('/')?.let { was -> own.all { it.name in was } } == true
    LaunchedEffect(visited) { if (!visited) before = null }
    // A file may come in the place of one that is here, under the same name. Once a copy begins, the step has been taken.
    val busy = coming != null
    LaunchedEffect(busy) { if (busy) before = null }
    val known = remember(own) { own.associateWith { Recommended.of(it) } }
    // What is on the phone already is not offered again, unless the advice under it is to fetch its file once more.
    val missing = Recommended.of(kind).filter { option -> own.none { known[it] == option && it.name !in hurts && !fetchAgain(notes[it.name]?.trial, it.sharp) } }
    val (leading, others) = missing.partition { if (foreign && kind == ModelKind.Speech) it.whisper else it.first }
    val offered = leading.isNotEmpty() || (more && others.isNotEmpty())
    val errors = { model: Recommended? -> model?.errors.takeUnless { foreign } }
    val measured = known.values.any { errors(it) != null } || leading.any { errors(it) != null } || (more && others.any { errors(it) != null })
    val messages = LocalMessages.current
    val waits = occupied || trying != null
    val tryOut = actions.tryOut?.let { start ->
        { model: ModelFile -> if (waits) messages.show("Τώρα έχω άλλη δουλειά. Δοκίμασε μόλις τελειώσω.", Glyphs.Ear) else start(model) }
    }
    val download = { option: Recommended ->
        before = own.joinToString("/") { it.name }
        wanted = option.fileName
        actions.download(option)
    }
    // A touch is answered at once, wherever on the screen the rest of it shows.
    val named = { model: ModelFile -> known[model]?.title ?: Recommended.title(model) }
    val use = { model: ModelFile ->
        messages.show(
            if (model.active) "Το ${named(model)} είναι ήδη σε χρήση." else if (kind == ModelKind.Speech) "Τώρα ακούει το ${named(model)}." else "Τώρα απαντά το ${named(model)}.",
            if (kind == ModelKind.Speech) Glyphs.Ear else Glyphs.Mind,
        )
        actions.activate(model)
    }

    Glass(Modifier.fillMaxWidth(), accent = if (own.any { it.active }) color else Color.White) {
        Column(Modifier.padding(vertical = 8.dp).animateContentSize(spring(0.9f, 400f))) {
            for (model in own) {
                ModelRow(model, known[model]?.title, errors(known[model]), color, { use(model) }, { forget = model }) {
                    val first = own.firstOrNull { it.active }
                    if (kind == ModelKind.Speech) {
                        val joined = model.name in council
                        val join = actions.listenAlong?.takeIf { !model.active && first != null }
                        Experience(model, notes[model.name] ?: EarNote(), trying, tryOut?.let { { it(model) } }, waits, color, joined, join?.let { { it(model, !joined) } })
                    } else {
                        doing(model, engine, waiting == model.name, troubles[model.name], paces[model.name], color, Ink.Faint)?.let { Doing(it) }
                        hurts[model.name]?.let { Text(it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = Ink.Coral) }
                        actions.thinkAlong?.takeIf { !model.active && first != null }?.let { join ->
                            val joined = model.name in council
                            val full = own.count { !it.active && it.name in council } >= ModelStore.MOST_MINDS - 1
                            Joining(if (joined) "Σκέφτεται μαζί" else "Να σκέφτεται μαζί", joined, color, Modifier.padding(top = 6.dp, bottom = 4.dp)) {
                                if (!joined && full) {
                                    messages.show("Μαζί σκέφτονται το πολύ τρεις. Βγάλε πρώτα έναν από τους άλλους.", Glyphs.Mind)
                                } else {
                                    messages.show(if (joined) "Το ${named(model)} δεν σκέφτεται πια μαζί." else "Το ${named(model)} σκέφτεται μαζί με το ${named(first!!)}.", Glyphs.Mind)
                                    join(model, !joined)
                                }
                            }
                        }
                    }
                }
            }
            if (kind == ModelKind.Speech && own.isNotEmpty() && (tryOut != null || own.any { notes[it.name]?.trial != null })) {
                Text(
                    "Στη δοκιμή ένα μοντέλο ακούει τρεις ελληνικές προτάσεις που τις ξέρω, σαν να διαβάζονται από μακριά, και μετράω πόσες από τις ${Trial.WORDS} λέξεις γράφει σωστά. " +
                        "Σε υπολογιστή το Cohere Transcribe 2 γράφει τις ${Trial.LARGE_WRITES} και το Nano τις ${Trial.NANO_WRITES}: αν εδώ βγουν πολύ λιγότερες, κάτι στο κινητό το εμποδίζει.",
                    Modifier.padding(start = 58.dp, end = 16.dp, top = 2.dp, bottom = 4.dp), style = MaterialTheme.typography.labelSmall, color = Ink.Faint,
                )
            }
            if (kind == ModelKind.Speech && own.isNotEmpty()) Together(own, models.any { it.kind == ModelKind.Chat && it.active }, judges, actions)
            if (kind == ModelKind.Chat && own.size > 1 && own.any { it.active } && actions.thinkAlong != null) {
                Text(
                    "Όσοι σκέφτονται μαζί (ως τρεις) απαντούν με τη σειρά, ο καθένας μόνος του. Μετά αυτός που είναι σε χρήση διαλέγει ποια απάντηση είναι η πιο σωστή, και αυτή κρατάω. " +
                        "Βάλε σε χρήση τον πιο δυνατό. Στη μνήμη χωράει ένας κάθε φορά, γι' αυτό ο χρόνος του καθενός προστίθεται. Δεν έχω μετρήσει πόσο λιγότερα λάθη κάνουν έτσι.",
                    Modifier.padding(start = 58.dp, end = 16.dp, top = 2.dp, bottom = 4.dp), style = MaterialTheme.typography.labelSmall, color = Ink.Faint,
                )
            }
            if (own.isEmpty()) {
                Text(
                    if (kind == ModelKind.Speech) "Δεν έχω ακόμα ακοή. Χρειάζομαι ένα μοντέλο ακοής για να γράφω όσα ακούω." else "Δεν έχω ακόμα νου. Χρειάζομαι ένα μοντέλο συνομιλίας (αρχείο .gguf) για να απαντώ.",
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Text,
                )
            }
            if (dull) {
                Text(
                    "Αυτό το μοντέλο χάνει λόγια που λέγονται από μακριά και γράφει λέξεις που δεν υπάρχουν. Το Cohere Transcribe 2 ακούει πολύ καλύτερα, και ψάχνει κάθε λέξη στο λεξικό.",
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Text,
                )
            }
            if (offered) {
                val others = if (kind == ModelKind.Speech) {
                    "Αυτά δεν είναι ακόμα μέσα στην εφαρμογή. Πάτα ένα για να το κατεβάσεις, ή για να μου το δώσεις αν το έχεις ήδη κατεβάσει"
                } else {
                    "Αυτοί δεν είναι ακόμα μέσα στην εφαρμογή. Πάτα έναν για να τον κατεβάσεις, ή για να μου τον δώσεις αν τον έχεις ήδη κατεβάσει"
                }
                Step(1, if (own.isEmpty()) "Πάτα ένα για να το κατεβάσεις, ή για να μου το δώσεις αν το έχεις ήδη κατεβάσει" else others, color)
            }
            val fetched = { option: Recommended -> visited && option.fileName == wanted }
            val ask = { option: Recommended -> if (option.title == coming) messages.show("Το ${option.title} αντιγράφεται ήδη.", Glyphs.Import) else wish = option }
            for (option in leading) Suggestion(option, errors(option), color, fetched(option), option.title == coming) { ask(option) }
            AnimatedVisibility(more, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Column { for (option in others) Suggestion(option, errors(option), color, fetched(option), option.title == coming) { ask(option) } }
            }
            if (others.isNotEmpty() && !more) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp).touchable(RoundedCornerShape(18.dp), glow = color) { more = true }
                        .padding(start = 34.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (leading.isEmpty()) "Άλλα μοντέλα για δοκιμή" else "Κι άλλα για δοκιμή", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Ink.Soft)
                    Icon(Glyphs.Plus, null, Modifier.padding(start = 10.dp).size(20.dp), tint = Ink.Soft)
                }
            }
            if (measured) {
                Text(
                    "Τα λάθη μετρήθηκαν με τη μηχανή αυτής της εφαρμογής, σε ελληνικά που διαβάζονται, σαν από τρία μέτρα μακριά. Σε ζωντανή κουβέντα περίμενε περισσότερα.",
                    Modifier.padding(start = 40.dp, end = 16.dp, top = 6.dp, bottom = 2.dp), style = MaterialTheme.typography.labelSmall, color = Ink.Faint,
                )
            }
            if (offered) {
                Step(
                    2,
                    if (visited && wanted.isNotEmpty()) {
                        "Όταν κατέβει ολόκληρο, πάτα «Επιλογή αρχείου» και μετά μία φορά πάνω στο $wanted"
                    } else {
                        "Τις «Λήψεις» του κινητού δεν τις βλέπω από εδώ. Πάτα «Επιλογή αρχείου» και μετά μία φορά πάνω στο όνομα του αρχείου"
                    },
                    color,
                )
            }
            news()
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                val lit = visited && !busy
                val phase = rememberPulse(2_600)
                InkButton(
                    "Επιλογή αρχείου", actions.pick, Modifier.weight(1f).then(if (lit) Modifier.signalEdge(color, 30.dp, phase) else Modifier), icon = Glyphs.Import,
                    style = if (own.isEmpty() || dull || visited) ButtonStyle.Signal else ButtonStyle.Quiet,
                )
            }
        }
    }
    wish?.let { option ->
        InkSheet({ wish = null }) { close ->
            SheetTitle(option.title, "${option.size.replace(' ', '\u00A0')}, αρχείο ${option.fileName}")
            SheetAction(Glyphs.Check, "Το έχω ήδη κατεβάσει", { close(actions.pick) }, "Ανοίγει η λίστα με τις «Λήψεις» σου. Πάτα μία φορά πάνω στο όνομα του αρχείου, και τα υπόλοιπα τα κάνω εγώ.")
            SheetAction(Glyphs.Import, "Κατέβασέ το τώρα", { close { download(option) } }, "Ανοίγει ο περιηγητής και το κατεβάζει. Όταν τελειώσει, γύρνα εδώ και πάτα ξανά το όνομά του.")
        }
    }
    forget?.let { model ->
        ForgetSheet("Να διαγραφεί το «${known[model]?.title ?: model.name}»;", "Θα ελευθερωθούν ${ModelStore.gigabytes(model.sizeBytes)}. Μπορείς να το ξαναφέρεις από το αρχείο του.", { forget = null }) { actions.delete(model) }
    }
}

/** What it means that several models listen together, and whether the brain has a say. */
@Composable
private fun Together(own: List<ModelFile>, brain: Boolean, judges: Boolean, actions: ModelActions) {
    val several = actions.listenAlong != null && own.size > 1
    val judge = actions.judge?.takeIf { brain && own.any { it.sharp } }
    if (several) {
        Text(
            "Όσα ακούν μαζί βγάζουν ένα κείμενο. Το γράφει το καλύτερό τους, και όπου διστάζει κρατάω τη δική του εκδοχή που ταιριάζει με όσα άκουσαν τα άλλα. " +
                "Μην περιμένεις πολλά: στις μετρήσεις μου έκαναν σχεδόν όσα λάθη κάνει το καλύτερο μόνο του, και ο χρόνος του καθενός προστίθεται.",
            Modifier.padding(start = 58.dp, end = 16.dp, top = 2.dp, bottom = 4.dp), style = MaterialTheme.typography.labelSmall, color = Ink.Faint,
        )
    }
    if (judge != null) {
        SettingSwitch(Glyphs.Mind, "Κρίνει και ο νους", "Διαβάζει τις εκδοχές όπου η ακοή διστάζει και λέει ποια βγάζει νόημα. Δεν γράφει δικές του λέξεις.", judges, judge)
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

/**
 * A model to try: a touch asks whether its file is on the phone already or is to be downloaded.
 *
 * @param errors its wrong words in a hundred, when that is worth saying
 * @param fetched the browser was asked for it just now
 * @param coming its file is on its way into the app
 */
@Composable
private fun Suggestion(option: Recommended, errors: Int?, color: Color, fetched: Boolean, coming: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp).touchable(RoundedCornerShape(18.dp), if (coming) null else "Προσθήκη", glow = color, onClick = onClick)
            .padding(start = 34.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            // The number and its unit stay on one line.
            Text("${option.title} · ${option.size.replace(' ', '\u00A0')}", style = MaterialTheme.typography.titleSmall, color = Ink.Text)
            errors?.let { Text(mistakes(it), style = MaterialTheme.typography.bodySmall, color = color) }
            Text(option.why, style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
            if (fetched) Text("Όταν κατέβει ολόκληρο, πάτα εδώ για να μου το δώσεις.", Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = color)
        }
        // Nobody is to take this for one that is in the app and only has to be chosen.
        Column(Modifier.padding(start = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(if (coming) Glyphs.Import else Glyphs.Plus, null, Modifier.size(20.dp), tint = color)
            Text(if (coming) "Έρχεται…" else "Προσθήκη", style = MaterialTheme.typography.labelSmall, color = color)
        }
    }
}

/**
 * @param title what the model is called, when it is one of those that are suggested
 * @param errors its wrong words in a hundred, when they were counted and are worth saying
 * @param more what else there is to say about it
 */
@Composable
private fun ModelRow(model: ModelFile, title: String?, errors: Int?, color: Color, onChoose: () -> Unit, onDelete: () -> Unit, more: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp).touchable(RoundedCornerShape(18.dp), "Χρήση αυτού του μοντέλου", role = Role.RadioButton, glow = color, onClick = onChoose)
            .padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LivingDot(model.active, color)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                title ?: model.name.removeSuffix(".gguf").removeSuffix(".bin"), style = MaterialTheme.typography.titleSmall, color = if (model.active) Ink.Text else Ink.Soft,
                // A name that was chosen for people is short and is shown whole, also in large letters.
                maxLines = if (title != null) 4 else 2, overflow = TextOverflow.Ellipsis,
            )
            Text(ModelStore.gigabytes(model.sizeBytes) + if (model.active) " · σε χρήση" else "", style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
            errors?.let { Text(mistakes(it), style = MaterialTheme.typography.bodySmall, color = Ink.Faint) }
            more()
        }
        GlyphButton(Glyphs.Trash, "Διαγραφή", onDelete, tint = Ink.Faint, glyphSize = 19.dp)
    }
}

/** What there is to say about a model on this phone. [progress] is null when something is going on of which nobody can say how far it is. */
private class Doing(val text: String, val color: Color, val working: Boolean = false, val progress: Float? = null, val bad: Boolean = false)

@Composable
private fun Doing(it: Doing, modifier: Modifier = Modifier) {
    Text(it.text, modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = it.color)
    if (it.working) AxonProgress(it.progress, Modifier.padding(top = 2.dp, bottom = 4.dp), it.color, 4.dp)
}

/**
 * Whether a mind works on this phone: what is being done with it right now, what went wrong, and how fast it is.
 * About the one in use there always is something to say.
 *
 * @param engine what the engine does, with this one or with another
 * @param waits it has been chosen, and something else has to be finished first
 * @param color for what is going on, and [quiet] for what is only worth knowing
 */
private fun doing(model: ModelFile, engine: LlmState, waits: Boolean, trouble: String?, pace: Tuning?, color: Color, quiet: Color): Doing? {
    val speed = pace?.let { if (it.gpuWins) it.gpuOutputSpeed else it.outputSpeed }?.let { "γράφει ${number(it)} σύμβολα το δευτερόλεπτο" }
    val own = engine.takeIf { it.who?.name == model.name }
    return when {
        own is LlmState.Waking -> Doing("Ανοίγει… ${(own.progress * 100).toInt()}%", color, true, own.progress)
        own is LlmState.Tuning -> Doing("Άνοιξε. Μετράω πόσο γρήγορα γράφει…", color, true)
        own is LlmState.Ready -> Doing(listOfNotNull("Άνοιξε και είναι έτοιμο", speed).joinToString(", "), color)
        waits -> Doing("Ανοίγει μόλις τελειώσει αυτό που κάνει τώρα ο άλλος νους…", color, true)
        trouble != null -> Doing(trouble, Ink.Coral, bad = true)
        model.active -> Doing(listOfNotNull("Κοιμάται, και ανοίγει με την πρώτη ερώτηση.", speed?.let { "Εδώ $it" }).joinToString(" "), quiet)
        else -> speed?.let { Doing("Εδώ $it", quiet) }
    }
}

/** The same for a hearing model that has just come in. */
private fun doing(model: ModelFile, trying: Trying?, trial: Trial?): Doing = when {
    trying?.model == model.name -> Doing("Το δοκιμάζω τώρα: ακούει τρεις έτοιμες προτάσεις…", Ink.Teal, true, trying.fraction)
    trial == null -> Doing("Η δοκιμή του αρχίζει μόλις είναι ελεύθερο το κινητό.", Ink.PaleGold)
    trial.failed(model.sharp) || trial.hurt > 0 -> Doing(trialInWords(trial, model.sharp), Ink.Coral, bad = true)
    else -> Doing(trialInWords(trial, model.sharp), Ink.Teal)
}

private fun mistakes(inAHundred: Int) = "${Format.count(inAHundred, "λάθος", "λάθη")} στις 100 λέξεις"

/**
 * How a hearing model has done on this phone, and the way to try it.
 *
 * @param onTry null where a trial cannot be asked for
 * @param waits there is other work now, and a touch only says so
 * @param joined it listens along with the one in use
 * @param onJoin null where that cannot be chosen
 */
@Composable
private fun Experience(model: ModelFile, note: EarNote, trying: Trying?, onTry: (() -> Unit)?, waits: Boolean, color: Color, joined: Boolean, onJoin: (() -> Unit)?) {
    note.pace?.let { Text(paceInWords(it), style = MaterialTheme.typography.bodySmall, color = Ink.Faint) }
    val running = trying?.takeIf { it.model == model.name }
    if (running != null) {
        val step = when (running.step) {
            Trying.Step.File -> "Ελέγχω το αρχείο του, κομμάτι κομμάτι…"
            Trying.Step.Listening -> "Ακούει τρεις έτοιμες προτάσεις…"
            Trying.Step.OtherWay -> "Δεν τα κατάφερε. Ακούει ξανά, με άλλον τρόπο…"
        }
        Text(step, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = color)
        AxonProgress(running.fraction, Modifier.padding(top = 2.dp, bottom = 4.dp), color, 4.dp)
        return
    }
    val trial = note.trial
    val bad = trial != null && (trial.failed(model.sharp) || trial.hurt > 0)
    if (trial != null) Text(trialInWords(trial, model.sharp), style = MaterialTheme.typography.bodySmall, color = if (bad) Ink.Coral else color)
    if (onTry == null && onJoin == null) return
    FlowRow(Modifier.padding(top = 6.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (onJoin != null) Joining(if (joined) "Ακούει μαζί" else "Να ακούει μαζί", joined, color, onClick = onJoin)
        if (onTry != null) InkChip(if (trial == null) "Δοκιμή" else "Δοκιμή ξανά", Modifier.alpha(if (waits) 0.45f else 1f), icon = Glyphs.Ear, accent = color, onClick = onTry)
        // Whoever makes the app does not have this phone in their hands.
        val details = note.details
        if ((bad || note.troubled) && details != null) {
            val context = LocalContext.current
            val messages = LocalMessages.current
            InkChip("Αντιγραφή στοιχείων", icon = Glyphs.Copy, accent = color) {
                context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(model.name, details))
                messages.show("Αντέγραψα τι έχει βρεθεί για αυτό. Δεν έχει μέσα τίποτα από τις συνομιλίες σου.", Glyphs.Copy)
            }
        }
    }
}

/** Takes a model into the company of the one in use, or out of it. */
@Composable
private fun Joining(text: String, joined: Boolean, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) =
    InkChip(text, modifier.semantics { toggleableState = ToggleableState(joined) }, selected = joined, icon = if (joined) Glyphs.Check else Glyphs.Link, accent = color, onClick = onClick)

/** How long a hearing model has needed on this phone for a minute of what it was given, for whoever compares two of them. */
internal fun paceInWords(seconds: Int): String = "Εδώ θέλει " + when {
    // A number and its unit stay on one line.
    seconds < 60 -> Format.count(seconds, "δευτερόλεπτο", "δευτερόλεπτα").replace(' ', '\u00A0')
    seconds < 3_600 && seconds % 60 > 0 -> "${Format.time(seconds * 1000L)}\u00A0λεπτά"
    else -> Format.length(seconds * 1000L)
} + " για κάθε λεπτό που ακούει"

/** Whether another copy of the file may mend what a trial has shown: when it is damaged, or when nobody knows how it should be and nothing else is left to try. */
internal fun fetchAgain(trial: Trial?, sharp: Boolean): Boolean =
    trial != null && (trial.hurt > 0 || trial.pieces == 0 && trial.failed(sharp) && !trial.tooMuch && trial.end != Trial.End.Foreign && !trial.mayYetWork(sharp))

/** What came of a trial, and what to do about it. Only a model that is known to be good at Greek is judged by it. */
internal fun trialInWords(trial: Trial, sharp: Boolean): String {
    val wrote = "Στη δοκιμή έγραψε σωστά ${trial.right} από τις ${Trial.WORDS} λέξεις"
    val works = !trial.failed(sharp)
    if (trial.hurt > 0) return (if (works) "$wrote, αλλά το αρχείο του " else "Το αρχείο του ") + damaged(trial.hurt, trial.pieces)
    if (works) return if (trial.light == true) "$wrote. Ακούει με τρόπο που θέλει λίγη μνήμη, γιατί ο συνηθισμένος εδώ δεν δούλεψε." else wrote
    val what = when (trial.end) {
        Trial.End.Done -> "$wrote. Δεν δουλεύει σωστά σε αυτό το κινητό."
        Trial.End.Unreadable -> if (trial.pieces > 0) "Δεν μπόρεσα να το ανοίξω σε αυτό το κινητό." else "Το αρχείο του δεν διαβάζεται."
        Trial.End.Foreign -> "Το αρχείο του είναι γραμμένο για άλλο πρόγραμμα ή για άλλη έκδοση, και δεν το διαβάζω."
        Trial.End.Broken -> "Σταμάτησε από σφάλμα."
        Trial.End.Fatal -> "Όσο άκουγε, η εφαρμογή έκλεισε απότομα. Μάλλον δεν του φτάνει η μνήμη του κινητού."
        Trial.End.Slow -> "Η δοκιμή του κράτησε πάνω από πέντε λεπτά και τη σταμάτησα. Είναι πολύ αργό για αυτό το κινητό."
    }
    val now = when {
        trial.end == Trial.End.Foreign -> "Μην το κατεβάσεις ξανά, πάρε ένα από αυτά που προτείνω."
        // What was too much for the phone in one way may do in the other.
        trial.mayYetWork(sharp) && trial.tooMuch -> "Στην επόμενη δοκιμή θα ακούσει με τρόπο που θέλει πολύ λιγότερη μνήμη."
        trial.mayYetWork(sharp) -> "Μην το κατεβάσεις ακόμα ξανά: στην επόμενη δοκιμή θα ελέγξω το αρχείο του" + if (sharp) ", και αν χρειαστεί θα ακούσει με δεύτερο τρόπο." else "."
        trial.end == Trial.End.Fatal -> "Διάλεξε ένα μικρότερο."
        trial.end == Trial.End.Slow -> "Διάλεξε άλλο."
        // The file is not to blame, and nobody is to spend another gigabyte on it.
        trial.pieces > 0 -> "Το αρχείο του είναι σωστό, μην το κατεβάσεις ξανά. Διάλεξε άλλο."
        else -> "Κατέβασε ξανά το αρχείο του, ή διάλεξε άλλο."
    }
    return "$what $now" + if (trial.tooMuch) " Όσο υπάρχει άλλο μοντέλο ακοής, δεν του δίνω συνομιλία πριν περάσει τη δοκιμή («Δοκιμή ξανά»)." else ""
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

/**
 * A file on its way in, then how that ended, and then what becomes of the model: whoever has chosen a file waits for that, and looks here.
 * The card comes into view by itself: a file may also be handed over from outside, while the page stands somewhere else.
 *
 * @param pick asks for a file once more
 * @param within the section where the file was asked for, null when it was asked for in another place
 * @param ask leads to where a mind can be asked something, null where there is no such way
 * @param read what went wrong has been here for somebody to read: then it is not told again
 */
@Composable
fun ImportCard(state: WorkshopState, cancel: () -> Unit, dismiss: () -> Unit, pick: () -> Unit, within: ModelKind? = null, ask: (() -> Unit)? = null, read: () -> Unit = {}) {
    val news = state.importing
    val last = lastOf(news)
    val messages = LocalMessages.current
    val place = remember { BringIntoViewRequester() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    // The page goes on behind the clock and behind the buttons of the phone, where nothing of it can be read or touched.
    val above = with(LocalDensity.current) { (WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp).toPx() }
    val below = with(LocalDensity.current) { (WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 14.dp).toPx() }
    val show = suspend { place.bringIntoView(Rect(0f, -above, size.width.toFloat(), size.height + below)) }
    LaunchedEffect(news == null, news?.round, news?.error, news?.arrived, news?.call) {
        if (news == null) return@LaunchedEffect
        // It has its full height only when it has come in.
        delay(400)
        show()
    }
    // It grows with what is said at the end. Whoever is looking at it sees all of that, and nobody else is taken away from where they are.
    var seen by remember { mutableStateOf(false) }
    LaunchedEffect(state.engine::class, state.trying == null) {
        delay(400)
        if (seen) show()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(news?.error, news?.round, seen) {
        if (news?.error == null || !seen) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(2_000)
            read()
        }
    }
    AnimatedVisibility(news != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        val shown = last ?: return@AnimatedVisibility
        // As it is now, and not as it was when it came in: another one may be in use by this time.
        val came = shown.model?.takeIf { shown.arrived }?.let { model -> state.models?.firstOrNull { it.kind == model.kind && it.name == model.name } ?: model }
        val fate = when (came?.kind) {
            ModelKind.Chat -> doing(came, state.engine, state.waiting == came.name, state.troubles[came.name], state.paces[came.name], Ink.Gold, Ink.PaleGold)
                .takeIf { came.active || it?.working == true || it?.bad == true } ?: Doing("Στο μεταξύ διάλεξες άλλο. Πάτα το όνομά του στη λίστα, και απαντά αυτό.", Ink.PaleGold)
            ModelKind.Speech -> doing(came, state.trying, state.notes[came.name]?.trial)
            null -> null
        }
        Glass(
            Modifier.fillMaxWidth().onGloballyPositioned { seen = !it.boundsInRoot().isEmpty; size = it.size }
                .then(if (within != null) Modifier.padding(horizontal = 14.dp, vertical = 6.dp) else Modifier).bringIntoViewRequester(place),
            accent = if (shown.error != null || fate?.bad == true) Ink.Coral else Ink.Gold,
        ) {
            Row(Modifier.padding(start = 16.dp, end = if (shown.copying) 16.dp else 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (shown.error != null) {
                        Text(shown.error, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                        if (shown.again) InkButton("Διάλεξε ξανά", pick, Modifier.padding(top = 4.dp), icon = Glyphs.Import)
                    } else if (shown.arrived) {
                        val several = shown.names.size > 1
                        Text(
                            if (several) "Αντιγράφηκαν: ${shown.names.joinToString(", ")}" else if (came == null) "Αντιγράφηκε" else "Αντιγράφηκε το ${Recommended.title(came)}",
                            style = MaterialTheme.typography.titleSmall, color = Ink.Text,
                        )
                        // What follows is said about this one.
                        if (several && came?.kind == ModelKind.Chat && came.active) Text("Σε χρήση μπήκε το ${Recommended.title(came)}.", style = MaterialTheme.typography.bodySmall, color = Ink.PaleGold)
                        if (came != null && within != null && came.kind != within) {
                            Text(
                                if (came.kind == ModelKind.Chat) "Είναι μοντέλο συνομιλίας. Το έβαλα πιο κάτω, στον Νοῦ." else "Είναι μοντέλο ακοής. Το έβαλα πιο πάνω, στην Ἀκοή.",
                                style = MaterialTheme.typography.bodySmall, color = Ink.PaleGold,
                            )
                        }
                        fate?.let { Doing(it) }
                        if (shown.mended > 0) {
                            Text("Είχε ${Format.count(shown.mended, "χαλασμένο κομμάτι", "χαλασμένα κομμάτια")}. Το διόρθωσα από το προηγούμενο αρχείο σου.", style = MaterialTheme.typography.bodySmall, color = Ink.Teal)
                        }
                        if (fate == null || !fate.working && !fate.bad) {
                            Text("Το αρχείο στις «Λήψεις» δεν χρειάζεται πια. Μπορείς να το σβήσεις για να ελευθερωθεί χώρος.", style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
                        }
                        if (ask != null && came?.active == true && (state.engine as? LlmState.Ready)?.who?.name == came.name) InkButton("Ρώτα το κάτι", ask, Modifier.padding(top = 4.dp), icon = Glyphs.Oracle)
                    } else {
                        Text("Αντιγράφω το ${shown.name.ifEmpty { "μοντέλο" }}… ${(shown.fraction * 100).toInt()}%", style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                        AxonProgress(shown.fraction, thickness = 5.dp)
                        Text(
                            (if (shown.of > 1) "Αρχείο ${shown.nth} από ${shown.of}. " else "") + "Μπορείς να κάνεις άλλα στο μεταξύ, συνεχίζω και όταν φύγεις από εδώ.",
                            style = MaterialTheme.typography.bodySmall, color = Ink.Soft,
                        )
                        // In words: what ends here would have to be begun from the start.
                        InkChip("Ακύρωση", icon = Glyphs.Close) {
                            cancel()
                            messages.show("Σταμάτησα την αντιγραφή.", Glyphs.Close)
                        }
                    }
                }
                if (!shown.copying) GlyphButton(Glyphs.Close, "Κλείσιμο", dismiss, tint = Ink.Faint)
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

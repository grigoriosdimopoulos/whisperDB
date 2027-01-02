package com.whisperlm.app.ui.screens.workshop

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whisperlm.app.core.settings.EarNote
import com.whisperlm.app.core.settings.GpuMode
import com.whisperlm.app.core.settings.Settings
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.llm.Tuning
import com.whisperlm.app.ml.models.Ear
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelImport
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.processing.Trying
import com.whisperlm.app.ui.brain.BrainMood
import com.whisperlm.app.ui.brain.Region
import com.whisperlm.app.ui.components.AxonProgress
import com.whisperlm.app.ui.components.ButtonStyle
import com.whisperlm.app.ui.components.Format
import com.whisperlm.app.ui.components.Glass
import com.whisperlm.app.ui.components.GlyphButton
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.InkChip
import com.whisperlm.app.ui.components.InkSheet
import com.whisperlm.app.ui.components.LocalMessages
import com.whisperlm.app.ui.components.SectionTitle
import com.whisperlm.app.ui.components.SettingSwitch
import com.whisperlm.app.ui.components.SheetTitle
import com.whisperlm.app.ui.components.ThinkingNet
import com.whisperlm.app.ui.components.lastOf
import com.whisperlm.app.ui.fadingAtBars
import com.whisperlm.app.ui.screenPadding
import com.whisperlm.app.ui.screens.oracle.Fact
import com.whisperlm.app.ui.screens.self.Thread
import com.whisperlm.app.ui.theme.Ink
import java.util.Locale
import kotlinx.coroutines.launch

data class WorkshopState(
    val models: List<ModelFile>?,
    val importing: ModelImport? = null,
    val settings: Settings? = null,
    val engine: LlmState = LlmState.Asleep,
    val testingGpu: Boolean = false,
    val tuning: Tuning? = null,
    val processor: String = "",
    val room: Room? = null,
    val listening: Boolean = false,
    /** Conversations that an older ear wrote down, although there is a better one now. */
    val dull: Int = 0,
    /** Conversations that are being listened to again. */
    val again: Int = 0,
    /** What this phone has found out about its hearing models, by the name of their file. */
    val notes: Map<String, EarNote> = emptyMap(),
    /** The hearing model that is being tried right now. */
    val trying: Trying? = null,
    /** What is wrong with a mind, and how fast each of them is here, by the name of its file. */
    val troubles: Map<String, String> = emptyMap(),
    val paces: Map<String, Tuning> = emptyMap(),
    /** The file of the mind that has been chosen and has to wait for its turn. */
    val waiting: String? = null,
    /** What is wrong with the file of a mind itself, by its name: another download may mend it. */
    val hurts: Map<String, String> = emptyMap(),
) {
    /** What to call the file that is being copied into the app. */
    val coming: String? get() = importing?.takeIf { it.copying }?.name
}

class WorkshopActions(
    val back: () -> Unit = {},
    val cancelImport: () -> Unit = {},
    val dismissImport: () -> Unit = {},
    val readImport: () -> Unit = {},
    val setLanguage: (String) -> Unit = {},
    val setGpu: (GpuMode) -> Unit = {},
    val testGpu: () -> Unit = {},
    val measureAgain: () -> Unit = {},
    val hearAgain: () -> Unit = {},
    val enough: () -> Unit = {},
    /** To where the mind can be asked something. */
    val ask: (() -> Unit)? = null,
    /** Hands over what has happened with the models, step by step. */
    val details: (() -> Unit)? = null,
)

@Composable
fun WorkshopScreen(model: WorkshopModel, back: () -> Unit, ask: () -> Unit) {
    val state = WorkshopState(
        model.models.collectAsStateWithLifecycle().value, model.importing.collectAsStateWithLifecycle().value, model.preferences.collectAsStateWithLifecycle().value,
        model.engine.collectAsStateWithLifecycle().value, model.testingGpu.collectAsStateWithLifecycle().value, model.tuning.collectAsStateWithLifecycle().value,
        model.processor.collectAsStateWithLifecycle().value, model.room.collectAsStateWithLifecycle().value, model.listening.collectAsStateWithLifecycle().value,
        model.dull.collectAsStateWithLifecycle().value.size, model.again.collectAsStateWithLifecycle().value, model.notes.collectAsStateWithLifecycle().value,
        model.trying.collectAsStateWithLifecycle().value, model.troubles.collectAsStateWithLifecycle().value, model.paces.collectAsStateWithLifecycle().value,
        model.waiting.collectAsStateWithLifecycle().value, model.hurts.collectAsStateWithLifecycle().value,
    )
    val context = LocalContext.current
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val actions = remember(model, context, messages) {
        WorkshopActions(back, model::cancelImport, model::dismissImport, model::readImport, model::setLanguage, model::setGpu, model::testGpu, model::measureAgain, model::hearAgain, model::enough, ask) {
            scope.launch {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Μνήμη", model.details()))
                messages.show("Αντέγραψα τι έγινε με τα μοντέλα. Επικόλλησέ το όπου θέλεις.", Glyphs.Copy)
            }
        }
    }
    WorkshopContent(state, rememberModelActions(model::add, model::activate, model::delete, model::tryOut, model::listenAlong, model::setJudge, model::thinkAlong), actions)
}

@Composable
fun WorkshopContent(state: WorkshopState, models: ModelActions, actions: WorkshopActions) {
    val copying = state.importing?.copying == true
    BrainMood(Region.Prefrontal, dim = 0.52f, activity = if (copying || state.testingGpu || state.trying != null) 0.6f else 0.1f)
    Column(
        Modifier.fillMaxSize().fadingAtBars(withBar = false).verticalScroll(rememberScrollState()).padding(screenPadding(withBar = false, extraTop = 8.dp, extraBottom = 30.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(Glyphs.Back, "Πίσω", actions.back, Modifier.padding(end = 6.dp))
            SectionTitle("ΕΡΓΑΣΤΗΡΙΟΝ", "Εδώ φτιάχνονται οι αισθήσεις και ο νους")
        }
        val all = state.models ?: return@Column
        // Under which heading a file was asked for last: there the person looks for what becomes of it. What came in another way is told at the top.
        var asked by rememberSaveable { mutableStateOf<ModelKind?>(null) }
        fun from(kind: ModelKind) = models.picking { asked = kind; models.pick() }
        @Composable fun News(within: ModelKind?) {
            if (asked == within) ImportCard(state, actions.cancelImport, actions.dismissImport, models.pick, within, actions.ask, actions.readImport)
        }
        Column(Modifier.widthIn(max = 640.dp).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            News(null)

            Heading(Glyphs.Ear, "Ἀκοή", "Το μοντέλο που γράφει όσα ακούω", Ink.Teal)
            val dull = Ear.of(all, state.settings?.language ?: "el") == Ear.Dull && all.none { it.sharp }
            ModelSection(
                ModelKind.Speech, all, state.coming, from(ModelKind.Speech), dull, state.notes, state.trying, occupied = copying || state.listening || state.testingGpu,
                foreign = (state.settings?.language ?: "el") !in Recommended.SHARP_LANGUAGES, council = state.settings?.council.orEmpty(), judges = state.settings?.judges == true,
            ) { News(ModelKind.Speech) }
            val rehearing = state.takeIf { it.dull > 0 || it.again > 0 }
            val lastRehearing = lastOf(rehearing)
            AnimatedVisibility(rehearing != null) { lastRehearing?.let { Rehearing(it, actions) } }

            Heading(Glyphs.Mind, "Νοῦς", "Το μοντέλο που σκέφτεται και απαντά")
            EngineCard(state, inRows = true)
            ModelSection(
                ModelKind.Chat, all, state.coming, from(ModelKind.Chat), council = state.settings?.minds.orEmpty(), engine = state.engine, troubles = state.troubles, paces = state.paces,
                waiting = state.waiting, hurts = state.hurts,
            ) { News(ModelKind.Chat) }

            Heading(Glyphs.Language, "Γλῶσσα", "Σε ποια γλώσσα μιλάτε συνήθως;", Ink.Violet)
            Languages(state.settings?.language ?: "el", actions.setLanguage)
            val ear = all.firstOrNull { it.kind == ModelKind.Speech && it.active }
            AnimatedVisibility(ear?.sharp == true && state.settings?.language !in Recommended.SHARP_LANGUAGES) {
                Text(
                    "Το μοντέλο ακοής που έχεις δεν ξέρει αυτή τη γλώσσα. Για αυτήν χρειάζεται το Whisper.", Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = Ink.Coral,
                )
            }

            if (all.any { it.kind == ModelKind.Chat && it.active }) {
                Heading(Glyphs.Bolt, "Τάχος", "Πόσο γρήγορα σκέφτεται αυτό το κινητό", Ink.Coral)
                Speed(state, actions)
            }

            state.room?.let { room ->
                Heading(Glyphs.Info, "Χῶρος", "Πόσο τόπο πιάνουν οι αναμνήσεις", Ink.Soft)
                Glass(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Fact("Ηχογραφήσεις", ModelStore.gigabytes(room.recordings))
                        Fact("Μοντέλα", ModelStore.gigabytes(room.models))
                        Fact("Ελεύθερα", ModelStore.gigabytes(room.free))
                    }
                }
            }
            actions.details?.let { details ->
                Column(Modifier.padding(horizontal = 4.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Αν ένα μοντέλο δεν έρχεται ή δεν ανοίγει, εδώ κρατάω τι έγινε, βήμα βήμα. Δεν έχει μέσα τίποτα από τις συνομιλίες σου.",
                        style = MaterialTheme.typography.bodySmall, color = Ink.Soft,
                    )
                    InkChip("Αντιγραφή στοιχείων", icon = Glyphs.Copy, onClick = details)
                }
            }
        }
    }
}

/** What an older ear wrote down can be written again by the new one. */
@Composable
private fun Rehearing(state: WorkshopState, actions: WorkshopActions) {
    var asking by remember { mutableStateOf(false) }
    val one = state.dull == 1
    Glass(Modifier.fillMaxWidth(), accent = Ink.Teal) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (state.again > 0) {
                Text("Ξανακούω ${Format.count(state.again, "συνομιλία", "συνομιλίες")}", style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                Text("Κάθε παλιό κείμενο μένει στη θέση του μέχρι να είναι έτοιμο το νέο.", style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
                InkButton(if (state.again == 1) "Άφησέ την όπως είναι" else "Άφησέ τες όπως είναι", actions.enough, Modifier.padding(top = 6.dp), style = ButtonStyle.Quiet)
            } else {
                Text("Πιο αδύναμη ακοή έγραψε ${Format.count(state.dull, "συνομιλία", "συνομιλίες")}", style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                Text(
                    if (one) "Με αυτήν που έχω τώρα μπορώ να την ξανακούσω και να τη γράψω σωστότερα." else "Με αυτήν που έχω τώρα μπορώ να τις ξανακούσω και να τις γράψω σωστότερα.",
                    style = MaterialTheme.typography.bodySmall, color = Ink.Soft,
                )
                InkButton(if (one) "Άκουσέ την ξανά" else "Άκουσέ τες ξανά", { asking = true }, Modifier.padding(top = 6.dp), icon = Glyphs.Ear)
            }
        }
    }
    if (asking) {
        InkSheet({ asking = false }) { close ->
            SheetTitle(
                if (one) "Να την ακούσω από την αρχή;" else "Να τις ακούσω από την αρχή;",
                (if (one) "Οι διορθώσεις που έκανες στο κείμενο" else "Οι διορθώσεις που έκανες στα κείμενα") +
                    " θα αντικατασταθούν. Τα ονόματα των φωνών μένουν. Για πολλές ώρες ήχου άφησε το κινητό στον φορτιστή.",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                InkButton("Άκυρο", { close {} }, Modifier.weight(1f), style = ButtonStyle.Quiet)
                InkButton("Άκου", { close(actions.hearAgain) }, Modifier.weight(1f), icon = Glyphs.Ear)
            }
        }
    }
}

/** Said in the oracle and in the workshop about a model like TinyLlama. */
const val POOR_GREEK = "Αυτός ο νους δεν ξέρει καλά ελληνικά"

private class Notice(val title: String, val text: String, /** Something is being done, and will be over soon. */ val working: Boolean)

/**
 * What the mind is doing while it is being set up, and what is wrong with it.
 *
 * @param inRows the rows of the models below say themselves which of them is being opened, and which did not open
 */
@Composable
fun EngineCard(state: WorkshopState, inRows: Boolean = false) {
    val engine = state.engine
    val notice = when {
        state.testingGpu -> Notice("Δοκιμάζω την κάρτα γραφικών", "Μπορεί να πάρει ένα με δύο λεπτά, και γίνεται μία φορά.", true)
        inRows && engine !is LlmState.Ready -> null
        engine is LlmState.Waking -> Notice("Ο νους ξυπνά… ${(engine.progress * 100).toInt()}%", "Φορτώνω το μοντέλο.", true)
        engine is LlmState.Tuning -> Notice("Μετράω τις δυνάμεις του κινητού", "Βρίσκω με πόσους πυρήνες γράφει πιο γρήγορα.", true)
        engine is LlmState.Failed -> Notice("Ο νους δεν ξύπνησε", engine.reason, false)
        engine is LlmState.Ready && !engine.model.knowsGreek -> Notice(POOR_GREEK, "Το λεξιλόγιό του δεν έχει ελληνικές λέξεις, γι' αυτό τις γράφει αργά και με λάθη. Το Gemma τις ξέρει.", false)
        else -> null
    }
    val last = lastOf(notice)
    AnimatedVisibility(notice != null) {
        val shown = last ?: return@AnimatedVisibility
        Glass(Modifier.fillMaxWidth(), accent = if (shown.working) Ink.Gold else Ink.Coral) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (shown.working) ThinkingNet(Modifier.padding(end = 14.dp).size(58.dp, 34.dp), hurry = 1.2f)
                    Column {
                        Text(shown.title, style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                        Text(shown.text, style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
                    }
                }
                if (shown.working) AxonProgress((engine as? LlmState.Waking)?.progress?.takeIf { !state.testingGpu }, thickness = 4.dp)
            }
        }
    }
}

@Composable
private fun Speed(state: WorkshopState, actions: WorkshopActions) {
    val tuning = state.tuning
    val busy = state.testingGpu || state.engine is LlmState.Tuning || state.engine is LlmState.Waking || state.listening || state.trying != null
    Glass(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 6.dp)) {
            Column(Modifier.padding(horizontal = 17.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (tuning == null) {
                    Text(
                        if (state.listening) "Θα μετρηθεί μόλις τελειώσω με τη συνομιλία που γράφω τώρα." else "Θα μετρηθεί μόλις ξυπνήσει ο νους.",
                        style = MaterialTheme.typography.bodyMedium, color = Ink.Soft,
                    )
                } else {
                    val works = tuning.gpu == Tuning.GpuResult.Works
                    val gpuChosen = tuning.gpuWins && state.settings?.gpu == GpuMode.Auto
                    Power(
                        "Επεξεργαστής", listOf(Format.count(tuning.threads, "πυρήνας", "πυρήνες"), state.processor).filter { it.isNotBlank() }.joinToString(" · "),
                        chosen = !gpuChosen, reads = tuning.promptSpeed, writes = tuning.outputSpeed,
                        fastest = if (works) maxOf(tuning.outputSpeed, tuning.gpuOutputSpeed) else tuning.outputSpeed,
                    )
                    Power(
                        "Κάρτα γραφικών",
                        when (tuning.gpu) {
                            Tuning.GpuResult.Untested -> "Δεν έχει δοκιμαστεί ακόμα"
                            Tuning.GpuResult.Unavailable -> "Δεν μπορεί να τρέξει αυτό το μοντέλο"
                            Tuning.GpuResult.Crashed -> "Ο οδηγός της κατέρρευσε στη δοκιμή, δεν τη χρησιμοποιώ"
                            Tuning.GpuResult.Wrong -> "Έκανε λάθη στη δοκιμή, δεν τη χρησιμοποιώ"
                            Tuning.GpuResult.Works -> tuning.gpuName
                        },
                        chosen = gpuChosen, reads = tuning.gpuPromptSpeed.takeIf { works }, writes = tuning.gpuOutputSpeed.takeIf { works },
                        fastest = maxOf(tuning.outputSpeed, tuning.gpuOutputSpeed),
                    )
                    Text(
                        if (state.listening) "Τώρα γράφω μια συνομιλία. Μετά μπορώ να μετρήσω ξανά." else "Σύμβολα το δευτερόλεπτο. Μια λέξη είναι ένα με τρία σύμβολα.",
                        style = MaterialTheme.typography.labelSmall, color = if (state.listening) Ink.Teal else Ink.Faint,
                    )
                }
            }
            Thread()
            SettingSwitch(Glyphs.Bolt, "Κάρτα γραφικών", "Μόνο αν η δοκιμή δείξει ότι είναι σωστή και πιο γρήγορη", state.settings?.gpu != GpuMode.Never) {
                actions.setGpu(if (it) GpuMode.Auto else GpuMode.Never)
            }
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                InkButton("Μέτρησε ξανά", actions.measureAgain, icon = Glyphs.Again, style = ButtonStyle.Quiet, enabled = !busy)
                if (tuning?.gpu == Tuning.GpuResult.Untested && state.settings?.gpu == GpuMode.Auto) {
                    InkButton("Δοκίμασε την κάρτα", actions.testGpu, icon = Glyphs.Bolt, enabled = !busy)
                }
            }
        }
    }
}

/** What one of the two computers inside the phone can do. */
@Composable
private fun Power(name: String, detail: String, chosen: Boolean, reads: Float?, writes: Float?, fastest: Float) {
    val accent = if (chosen) Ink.Gold else Ink.Faint
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmall, color = if (chosen) Ink.Text else Ink.Soft)
            if (chosen) Text("σε χρήση", style = MaterialTheme.typography.labelSmall, color = Ink.Gold)
        }
        if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
        if (reads != null && writes != null) {
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((speed, meaning) in listOf(reads to "διαβάζει", writes to "γράφει")) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(number(speed), style = MaterialTheme.typography.titleLarge, color = if (chosen) Ink.PaleGold else Ink.Soft)
                        Text(meaning, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall, color = Ink.Faint)
                    }
                }
            }
            AxonProgress((writes / fastest.coerceAtLeast(0.1f)).coerceIn(0.04f, 1f), Modifier.padding(top = 2.dp), color = accent, thickness = 4.dp)
        }
    }
}

internal fun number(perSecond: Float): String = String.format(Locale.forLanguageTag("el"), if (perSecond < 20) "%.1f" else "%.0f", perSecond)

private val COMMON = listOf("el" to "Ελληνικά", "" to "Βρες την εσύ", "en" to "Αγγλικά")
private val OTHERS = listOf(
    "sq" to "Αλβανικά", "ar" to "Αραβικά", "bg" to "Βουλγαρικά", "fr" to "Γαλλικά", "de" to "Γερμανικά", "da" to "Δανικά", "he" to "Εβραϊκά", "ja" to "Ιαπωνικά", "es" to "Ισπανικά",
    "it" to "Ιταλικά", "ca" to "Καταλανικά", "zh" to "Κινεζικά", "ko" to "Κορεατικά", "hr" to "Κροατικά", "no" to "Νορβηγικά", "nl" to "Ολλανδικά", "hu" to "Ουγγρικά", "uk" to "Ουκρανικά",
    "pl" to "Πολωνικά", "pt" to "Πορτογαλικά", "ro" to "Ρουμανικά", "ru" to "Ρωσικά", "sr" to "Σερβικά", "sv" to "Σουηδικά", "tr" to "Τουρκικά", "cs" to "Τσεχικά", "fi" to "Φινλανδικά", "hi" to "Χίντι",
)

@Composable
fun Languages(selected: String, onSelect: (String) -> Unit) {
    var more by remember { mutableStateOf(false) }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((code, name) in COMMON) InkChip(name, selected = selected == code, accent = Ink.Violet) { onSelect(code) }
        val other = OTHERS.firstOrNull { it.first == selected }
        InkChip(other?.second ?: "Άλλη…", selected = other != null, accent = Ink.Violet) { more = true }
    }
    if (more) {
        InkSheet({ more = false }) { close ->
            SheetTitle("Γλώσσα των συνομιλιών", "Όταν ξέρω τη γλώσσα από πριν, κάνω λιγότερα λάθη.")
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((code, name) in OTHERS) InkChip(name, selected = selected == code, accent = Ink.Violet) { close { onSelect(code) } }
            }
        }
    }
}

package com.whisperlm.app.ui.screens.self

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whisperlm.app.BuildConfig
import com.whisperlm.app.core.settings.BrainQuality
import com.whisperlm.app.core.settings.Settings
import com.whisperlm.app.domain.Person
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.processing.LearningState
import com.whisperlm.app.ui.brain.BrainMood
import com.whisperlm.app.ui.brain.Region
import com.whisperlm.app.ui.components.Choice
import com.whisperlm.app.ui.components.Epigraph
import com.whisperlm.app.ui.components.EpigraphView
import com.whisperlm.app.ui.components.Face
import com.whisperlm.app.ui.components.Format
import com.whisperlm.app.ui.components.Glass
import com.whisperlm.app.ui.components.GlyphButton
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.LocalMessages
import com.whisperlm.app.ui.components.SectionTitle
import com.whisperlm.app.ui.components.SettingRow
import com.whisperlm.app.ui.components.SettingSwitch
import com.whisperlm.app.ui.components.SpikeTrain
import com.whisperlm.app.ui.components.touchable
import com.whisperlm.app.ui.fadingAtBars
import com.whisperlm.app.ui.screenPadding
import com.whisperlm.app.ui.screens.person.PersonSheet
import com.whisperlm.app.ui.screens.person.VoiceCard
import com.whisperlm.app.ui.screens.person.VoiceSheet
import com.whisperlm.app.ui.screens.person.rememberMicrophone
import com.whisperlm.app.ui.theme.Ink
import kotlin.math.roundToLong

class SelfActions(
    val save: (Person) -> Unit = {},
    val pickPhoto: () -> Unit = {},
    val setBrain: (BrainQuality) -> Unit = {},
    val setHaptics: (Boolean) -> Unit = {},
    val learnVoice: () -> Unit = {},
    val finishLearning: () -> Unit = {},
    val stopLearning: () -> Unit = {},
    val forgetVoice: () -> Unit = {},
    val openWorkshop: () -> Unit = {},
    val openLicences: () -> Unit = {},
)

@Composable
fun SelfScreen(model: SelfModel, openWorkshop: () -> Unit, openLicences: () -> Unit) {
    val messages = LocalMessages.current
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) model.setPhoto(uri) { messages.show(it, Glyphs.Warning) }
    }
    val microphone = rememberMicrophone(model::learnVoice)
    val actions = remember(model) {
        SelfActions(
            save = model::save,
            pickPhoto = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            setBrain = model::setBrain,
            setHaptics = model::setHaptics,
            learnVoice = microphone,
            finishLearning = model::finishLearning,
            stopLearning = model::stopLearning,
            forgetVoice = model::forgetVoice,
            openWorkshop = openWorkshop,
            openLicences = openLicences,
        )
    }
    SelfContent(
        model.self.collectAsStateWithLifecycle().value, model.statistics.collectAsStateWithLifecycle().value, model.preferences.collectAsStateWithLifecycle().value,
        model.models.collectAsStateWithLifecycle().value, model.learning.collectAsStateWithLifecycle().value, actions,
    )
}

@Composable
fun SelfContent(self: Person?, statistics: Statistics?, settings: Settings?, models: List<ModelFile>?, learning: LearningState, actions: SelfActions) {
    BrainMood(Region.Self, dim = 0.40f, activity = 0.08f)
    var editing by remember { mutableStateOf(false) }
    var voice by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().fadingAtBars(withBar = true).verticalScroll(rememberScrollState()).padding(screenPadding(withBar = true)),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        SectionTitle("ΕΓΩ", "Εσύ και όσα θυμάμαι για σένα") {
            GlyphButton(Glyphs.Edit, "Στοιχεία", { editing = true }, tint = Ink.Soft)
        }
        Column(Modifier.widthIn(max = 640.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(13.dp)) {
            Box(Modifier.touchable(CircleShape, "Φωτογραφία") { if (self == null) editing = true else actions.pickPhoto() }) {
                Face(self?.name ?: "Μ", self?.photoPath, Ink.Gold, 138.dp, alive = true)
            }
            if (self == null) InkButton("Πώς σε λένε;", { editing = true }, icon = Glyphs.Edit) else Text(self.name, style = MaterialTheme.typography.headlineMedium, color = Ink.Text, textAlign = TextAlign.Center)

            Memories(statistics ?: Statistics())
            if (self != null) VoiceCard(self) { voice = true }

            Glass(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(vertical = 4.dp)) {
                    val hearing = models?.firstOrNull { it.kind == ModelKind.Speech && it.active }
                    val mind = models?.firstOrNull { it.kind == ModelKind.Chat && it.active }
                    SettingRow(
                        Glyphs.Workshop, "Εργαστήριον",
                        when {
                            models == null -> ""
                            hearing == null && mind == null -> "Λείπουν ακόμα η ακοή και ο νους"
                            hearing == null -> "Λείπει ακόμα η ακοή"
                            mind == null -> "Λείπει ακόμα ο νους"
                            else -> "Ακοή, νους, γλώσσα και ταχύτητα"
                        },
                        onClick = actions.openWorkshop,
                    )
                    Thread()
                    if (settings != null) {
                        SettingSwitch(Glyphs.Bolt, "Δόνηση", "Μικρές απαντήσεις στο άγγιγμα", settings.haptics, actions.setHaptics)
                        Thread()
                        SettingRow(
                            Glyphs.Mind, "Ο εγκέφαλος στο φόντο",
                            when (settings.brain) {
                                BrainQuality.Full -> "Πλήρης κίνηση, ακολουθεί και το χέρι σου"
                                BrainQuality.Calm -> "Πιο αργός, για να κρατά η μπαταρία"
                                BrainQuality.Off -> "Ακίνητος"
                            },
                        )
                        Choice(
                            listOf(BrainQuality.Full to "Ζωντανός", BrainQuality.Calm to "Ήρεμος", BrainQuality.Off to "Σβηστός"), settings.brain, actions.setBrain,
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 12.dp),
                        )
                    }
                }
            }
            Glass(Modifier.fillMaxWidth(), accent = Ink.Teal) {
                Column(Modifier.padding(vertical = 4.dp)) {
                    SettingRow(Glyphs.Eye, "Μόνο για τα μάτια σου", "Η εφαρμογή δεν έχει καν άδεια για το διαδίκτυο. Ό,τι ακούω μένει σε αυτό το κινητό.", color = Ink.Teal)
                    Thread()
                    SettingRow(Glyphs.Info, "Μνήμη ${BuildConfig.VERSION_NAME}", "Από τι είναι φτιαγμένη, και οι άδειες χρήσης", color = Ink.Teal, onClick = actions.openLicences)
                }
            }
            EpigraphView(Epigraph.Hippocrates, Modifier.widthIn(max = 460.dp).padding(top = 16.dp, start = 10.dp, end = 10.dp))
        }
    }
    if (editing) PersonSheet(self ?: Person(0, "", isSelf = true), { editing = false }, actions.save)
    if (voice && self != null) VoiceSheet(self, learning, { voice = false }, actions.learnVoice, actions.finishLearning, actions.stopLearning, actions.forgetVoice)
}

/** A hair-thin line between two settings. */
@Composable
internal fun Thread() {
    Spacer(Modifier.fillMaxWidth().padding(start = 55.dp, end = 16.dp).height(1.dp).background(Ink.Line.copy(alpha = 0.12f)))
}

@Composable
private fun Memories(statistics: Statistics) {
    Glass(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Counter(statistics.dialogues.toLong(), if (statistics.dialogues == 1) "συνομιλία" else "συνομιλίες", Modifier.weight(1f))
                val seconds = statistics.heardMs / 1_000
                when {
                    seconds >= 2 * 3_600 -> Counter(seconds / 3_600, "ώρες", Modifier.weight(1f))
                    seconds >= 60 -> Counter(seconds / 60, if (seconds < 120) "λεπτό" else "λεπτά", Modifier.weight(1f))
                    else -> Counter(seconds, if (seconds == 1L) "δεύτερο" else "δεύτερα", Modifier.weight(1f))
                }
                Counter(statistics.words, if (statistics.words == 1L) "λέξη" else "λέξεις", Modifier.weight(1f))
                Counter(statistics.people.toLong(), if (statistics.people == 1) "πρόσωπο" else "πρόσωπα", Modifier.weight(1f))
            }
            val active = statistics.days.count { it > 0 }
            SpikeTrain(
                statistics.heights, Modifier.fillMaxWidth().height(76.dp).padding(top = 10.dp),
                description = "Τις τελευταίες τέσσερις εβδομάδες άκουσα συνομιλίες ${Format.count(active, "ημέρα", "ημέρες")}",
            )
            Row(Modifier.fillMaxWidth().padding(top = 3.dp)) {
                Text("πριν από 4 εβδομάδες", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = Ink.Faint)
                Text("σήμερα", style = MaterialTheme.typography.labelSmall, color = Ink.Faint)
            }
        }
    }
}

/** A number that runs up to its value. */
@Composable
private fun Counter(value: Long, name: String, modifier: Modifier) {
    val run = remember { Animatable(0f) }
    LaunchedEffect(value) { run.animateTo(value.toFloat(), tween(1_100, 120, FastOutSlowInEasing)) }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        val shown = if (run.value == value.toFloat()) value else run.value.roundToLong()
        Text(if (shown >= 100_000) "${shown / 1000}χιλ." else Format.number(shown), style = MaterialTheme.typography.titleLarge, color = Ink.PaleGold, maxLines = 1)
        Text(name, style = MaterialTheme.typography.labelSmall, color = Ink.Soft, maxLines = 1)
    }
}

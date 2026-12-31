package com.whisperlm.app.ui.screens.self

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.whisperlm.app.ui.brain.BrainMood
import com.whisperlm.app.ui.brain.Region
import com.whisperlm.app.ui.components.Epigraph
import com.whisperlm.app.ui.components.EpigraphView
import com.whisperlm.app.ui.components.Glass
import com.whisperlm.app.ui.components.GlyphButton
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.InkSheet
import com.whisperlm.app.ui.components.SectionTitle
import com.whisperlm.app.ui.components.SheetTitle
import com.whisperlm.app.ui.components.touchable
import com.whisperlm.app.ui.fadingAtBars
import com.whisperlm.app.ui.screenPadding
import com.whisperlm.app.ui.theme.Ink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Work of others inside the app. [file] is its licence, in the assets. */
private class Part(val name: String, val does: String, val licence: String, val file: String)

private const val APACHE = "apache-2.0.txt"
private val PARTS = listOf(
    Part("llama.cpp · ggml", "Ο νους: τρέχει το μοντέλο συνομιλίας", "MIT", "llama.cpp.txt"),
    Part("transcribe.cpp", "Η ακοή: μου έδειξε πώς διαβάζεται το Cohere Transcribe 2", "MIT", "transcribe.cpp.txt"),
    Part("whisper.cpp", "Η ακοή με τα μοντέλα Whisper", "MIT", "whisper.cpp.txt"),
    Part("elspell", "Το ελληνικό λεξικό: 827 χιλιάδες λέξεις και μορφές τους", "MPL 1.1", "elspell.txt"),
    Part("FrequencyWords", "Λέξεις της καθομιλουμένης, από υποτίτλους ταινιών", "CC BY-SA 4.0", "frequencywords.txt"),
    Part("FLEURS", "Τρεις ελληνικές προτάσεις, για τη δοκιμή των μοντέλων ακοής", "CC BY 4.0", "fleurs.txt"),
    Part("Silero VAD", "Βρίσκει πού υπάρχει ομιλία", "MIT", "silero-vad.txt"),
    Part("NVIDIA Nemotron 3 Diarization", "Βρίσκει ποιος μιλά κάθε στιγμή, και όταν μιλάνε μαζί", "OpenMDW 1.1", "nemotron-diarization.txt"),
    Part("TIGER", "Χωρίζει δύο φωνές που μιλάνε ταυτόχρονα", "Apache 2.0", APACHE),
    Part("WeSpeaker CAM++", "Αναγνωρίζει ποιος μιλά. Έμαθε από το VoxCeleb (CC BY 4.0).", "Apache 2.0", APACHE),
    Part("ONNX Runtime", "Τρέχει τα μοντέλα των φωνών", "MIT", "onnxruntime.txt"),
    Part("JSON for Modern C++", "Διαβάζει τα πρότυπα συνομιλίας των μοντέλων", "MIT", "nlohmann-json.txt"),
    Part("OpenCL Headers", "Ο δρόμος προς την κάρτα γραφικών", "Apache 2.0", APACHE),
    Part("AndroidX, Compose, Media3", "Οθόνες, κίνηση, βάση δεδομένων και αναπαραγωγή", "Apache 2.0", APACHE),
    Part("Kotlin, Coroutines, Dagger Hilt", "Η γλώσσα και ο σκελετός", "Apache 2.0", APACHE),
    Part("GFS Neohellenic", "Τα γράμματα των επιγραφών", "SIL OFL 1.1", "OFL-gfsneohellenic.txt"),
    Part("Commissioner", "Τα γράμματα του κειμένου", "SIL OFL 1.1", "OFL-commissioner.txt"),
)

/** What the app is made of. */
@Composable
fun LicencesScreen(back: () -> Unit) {
    BrainMood(Region.Self, dim = 0.55f)
    var open by remember { mutableStateOf<Part?>(null) }
    Column(
        Modifier.fillMaxSize().fadingAtBars(withBar = false).verticalScroll(rememberScrollState()).padding(screenPadding(withBar = false, extraTop = 8.dp, extraBottom = 30.dp)),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(Glyphs.Back, "Πίσω", back, Modifier.padding(end = 6.dp))
            SectionTitle("ΤΕΧΝΙΤΑΙ", "Εκείνοι που με έφτιαξαν, και οι άδειές τους")
        }
        Glass(Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
            Column(Modifier.padding(vertical = 6.dp)) {
                for (part in PARTS) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp).touchable(RoundedCornerShape(18.dp), "Κείμενο της άδειας") { open = part }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(part.name, style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                            Text(part.does, style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
                        }
                        Text(part.licence, style = MaterialTheme.typography.labelMedium, color = Ink.Teal)
                    }
                }
            }
        }
        EpigraphView(Epigraph.Aeschylus, Modifier.widthIn(max = 460.dp).padding(top = 14.dp))
    }
    open?.let { part ->
        val assets = LocalContext.current.assets
        val text by produceState("", part) { value = withContext(Dispatchers.IO) { assets.open("licenses/${part.file}").bufferedReader().use { it.readText() } } }
        InkSheet({ open = null }) {
            SheetTitle(part.name, part.licence)
            Text(text.trim(), style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
        }
    }
}

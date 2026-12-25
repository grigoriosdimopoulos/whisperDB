package com.whisperlm.app.ui.screens.dialogue

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.whisperlm.app.core.text.Phonetics
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.Line
import com.whisperlm.app.domain.Speaker
import com.whisperlm.app.ui.components.ButtonStyle
import com.whisperlm.app.ui.components.Face
import com.whisperlm.app.ui.components.Format
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.InkChip
import com.whisperlm.app.ui.components.InkField
import com.whisperlm.app.ui.components.InkSheet
import com.whisperlm.app.ui.components.SheetAction
import com.whisperlm.app.ui.components.SheetTitle
import com.whisperlm.app.ui.theme.Ink
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Whose voice is this? */
@Composable
internal fun NameSheet(speaker: Speaker, view: DialogueView, onDismiss: () -> Unit, actions: DialogueActions, onSample: () -> Unit) {
    var name by remember { mutableStateOf(speaker.name.orEmpty()) }
    val guess = view.guesses[speaker.index]
    InkSheet(onDismiss) { close ->
        val save = { if (name.isNotBlank()) close { if (name.trim() != speaker.name) actions.name(speaker.index, name) } }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Face(speaker.label.removePrefix("Φωνή "), speaker.photoPath, Ink.voice(speaker.index), 58.dp, alive = true)
            Column(Modifier.weight(1f)) { SheetTitle("Ποιος μιλάει εδώ;", "${speaker.label} · ${Format.length(speaker.speechMs)} ομιλίας") }
        }
        if (view.lines.any { it.speaker == speaker.index }) InkButton("Άκου ένα δείγμα", onSample, icon = Glyphs.Voice, style = ButtonStyle.Quiet)
        if (guess != null) InkButton("Ναι: ${guess.name}", { close { actions.assign(speaker.index, guess.id) } }, Modifier.fillMaxWidth(), icon = Glyphs.Check)
        InkField(
            name, { name = it }, "Γράψε ένα όνομα", icon = Glyphs.Self,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { save() }),
        )
        val key = Phonetics.plain(name.trim())
        val fitting = view.known.filter { it.id != speaker.personId && (key.isEmpty() || name == speaker.name || key in Phonetics.plain(it.name)) }.take(12)
        if (fitting.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (person in fitting) {
                    InkChip(
                        if (person.isSelf) "${person.name} (εσύ)" else person.name, accent = Ink.voice(person.id.toInt()), leading = { Face(person.name, person.photoPath, Ink.voice(person.id.toInt()), 26.dp) },
                    ) { close { actions.assign(speaker.index, person.id) } }
                }
            }
        }
        InkButton("Αποθήκευση", { save() }, Modifier.fillMaxWidth(), enabled = name.isNotBlank() && name.trim() != speaker.name)
        if (speaker.personId != null) {
            Column {
                SheetAction(Glyphs.People, "Σελίδα προσώπου", { close { actions.openPerson(speaker.personId) } })
                SheetAction(Glyphs.Close, "Δεν μιλάει αυτό το πρόσωπο", { close { actions.assign(speaker.index, null) } }, "Η φωνή μένει χωρίς όνομα")
            }
        }
    }
}

/** What can be done with one line. */
@Composable
internal fun LineSheet(line: Line, speakers: List<Speaker>, onDismiss: () -> Unit, actions: DialogueActions) {
    var text by remember { mutableStateOf(line.text) }
    InkSheet(onDismiss) { close ->
        SheetTitle("Διόρθωση", "Στο ${Format.time(line.startMs)}. Ό,τι διορθώνεις το βρίσκω και στην αναζήτηση.")
        InkField(text, { text = it }, "Κείμενο", singleLine = false, maxLines = 8, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        if (speakers.size > 1) {
            Text("Το είπε", style = MaterialTheme.typography.labelMedium, color = Ink.Faint)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (speaker in speakers) {
                    InkChip(
                        speaker.label, selected = speaker.index == line.speaker, accent = Ink.voice(speaker.index),
                        leading = { Face(speaker.label.removePrefix("Φωνή "), speaker.photoPath, Ink.voice(speaker.index), 26.dp) },
                    ) { close { if (speaker.index != line.speaker) actions.move(line.id, speaker.index) } }
                }
            }
        }
        InkButton("Αποθήκευση", { close { actions.edit(line.id, text) } }, Modifier.fillMaxWidth(), enabled = text.isNotBlank() && text != line.text)
        Column {
            SheetAction(Glyphs.Play, "Άκου αυτή τη φράση", { actions.play(line.startMs, line.endMs) })
            SheetAction(Glyphs.Trash, "Διαγραφή της φράσης", { close { actions.edit(line.id, "") } }, color = Ink.Coral)
        }
    }
}

/** What the conversation is called, and when it took place. */
@Composable
internal fun RenameSheet(dialogue: Dialogue, onDismiss: () -> Unit, rename: (String, Long) -> Unit) {
    var title by remember { mutableStateOf(dialogue.title) }
    var at by remember { mutableLongStateOf(dialogue.recordedAt) }
    var picking by remember { mutableStateOf("") }
    val zone = ZoneId.systemDefault()
    InkSheet(onDismiss) { close ->
        SheetTitle("Τίτλος και ημερομηνία")
        InkField(
            title, { title = it }, "Τίτλος", icon = Glyphs.Text,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (title.isNotBlank()) close { rename(title, at) } }),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            InkChip(Format.day(at), icon = Glyphs.Clock) { picking = "date" }
            InkChip(Format.clock(at)) { picking = "time" }
        }
        InkButton("Αποθήκευση", { close { rename(title, at) } }, Modifier.fillMaxWidth(), enabled = title.isNotBlank())
    }
    if (picking == "date") {
        // The picker counts in days of Greenwich.
        val state = rememberDatePickerState(Instant.ofEpochMilli(at).atZone(zone).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = "" },
            confirmButton = {
                InkButton("Εντάξει", {
                    state.selectedDateMillis?.let { day ->
                        val time = Instant.ofEpochMilli(at).atZone(zone).toLocalTime()
                        at = Instant.ofEpochMilli(day).atZone(ZoneOffset.UTC).toLocalDate().atTime(time).atZone(zone).toInstant().toEpochMilli()
                    }
                    picking = ""
                }, Modifier.padding(8.dp))
            },
        ) { DatePicker(state) }
    }
    if (picking == "time") {
        val now = Instant.ofEpochMilli(at).atZone(zone)
        val state = rememberTimePickerState(now.hour, now.minute, true)
        TimePickerDialog(
            onDismissRequest = { picking = "" },
            confirmButton = {
                InkButton("Εντάξει", {
                    at = now.toLocalDate().atTime(LocalTime.of(state.hour, state.minute)).atZone(zone).toInstant().toEpochMilli()
                    picking = ""
                })
            },
            title = { Text("Ώρα", Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.titleMedium) },
        ) { TimePicker(state) }
    }
}

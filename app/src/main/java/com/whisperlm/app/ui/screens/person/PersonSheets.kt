package com.whisperlm.app.ui.screens.person

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.whisperlm.app.domain.Person
import com.whisperlm.app.processing.LearningState
import com.whisperlm.app.ui.brain.LocalBrain
import com.whisperlm.app.ui.components.AxonProgress
import com.whisperlm.app.ui.components.ButtonStyle
import com.whisperlm.app.ui.components.CellMood
import com.whisperlm.app.ui.components.Format
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.HearingCell
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.InkChip
import com.whisperlm.app.ui.components.InkField
import com.whisperlm.app.ui.components.InkSheet
import com.whisperlm.app.ui.components.LocalHaptics
import com.whisperlm.app.ui.components.SheetAction
import com.whisperlm.app.ui.components.SheetTitle
import com.whisperlm.app.ui.components.ThinkingNet
import com.whisperlm.app.ui.theme.Ink
import com.whisperlm.app.ui.theme.InscriptionFont

private val RELATIONS = listOf("Οικογένεια", "Σύντροφος", "Φιλία", "Δουλειά", "Πελάτης", "Γιατρός", "Σχολή")

/** @param person null for somebody new */
@Composable
fun PersonSheet(person: Person?, onDismiss: () -> Unit, save: (Person) -> Unit) {
    var name by remember { mutableStateOf(person?.name.orEmpty()) }
    var relation by remember { mutableStateOf(person?.relation.orEmpty()) }
    var age by remember { mutableStateOf(person?.age?.toString().orEmpty()) }
    var notes by remember { mutableStateOf(person?.notes.orEmpty()) }
    InkSheet(onDismiss) { close ->
        SheetTitle(if (person == null) "Νέο πρόσωπο" else if (person.isSelf) "Εσύ" else "Στοιχεία")
        InkField(name, { name = it }, "Όνομα", label = "Όνομα", icon = Glyphs.Self, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next))
        if (person?.isSelf != true) {
            InkField(
                relation, { relation = it }, "Τι σας συνδέει;", label = "Σχέση", icon = Glyphs.Link,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in RELATIONS) InkChip(option, selected = relation == option) { relation = if (relation == option) "" else option }
            }
        }
        InkField(age, { text -> age = text.filter { it.isDigit() }.take(3) }, "Ηλικία", label = "Ηλικία", icon = Glyphs.Clock, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next))
        InkField(notes, { notes = it }, "Ό,τι θέλεις να θυμάσαι", label = "Σημειώσεις", singleLine = false, minLines = 3, maxLines = 8, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        InkButton(
            "Αποθήκευση",
            { close { save((person ?: Person(0, "")).copy(name = name.trim(), relation = relation.trim(), age = age.toIntOrNull(), notes = notes.trim())) } },
            Modifier.fillMaxWidth(), enabled = name.isNotBlank(),
        )
    }
}

/** Something to say that is long enough and has every sound of the language in it. */
private const val TO_READ =
    "«Η μνήμη είναι ό,τι έχει ήδη γίνει. Δεν θυμόμαστε το παρόν, που το βλέπουμε, ούτε το μέλλον, που το περιμένουμε. " +
        "Όποιος θυμάται, λέει μέσα στην ψυχή του ότι κάτι το άκουσε, το ένιωσε ή το σκέφτηκε παλιότερα.»"

/** Teaches how somebody sounds. */
@Composable
fun VoiceSheet(person: Person, state: LearningState, onDismiss: () -> Unit, start: () -> Unit, finish: () -> Unit, cancel: () -> Unit, forget: () -> Unit) {
    val haptics = LocalHaptics.current
    val brain = LocalBrain.current
    val stop by rememberUpdatedState(cancel)
    DisposableEffect(Unit) { onDispose { stop() } }
    LaunchedEffect(state is LearningState.Done) {
        if (state is LearningState.Done) {
            haptics.confirm()
            brain.spark(10)
        }
    }
    InkSheet(onDismiss) { close ->
        SheetTitle(
            if (person.isSelf) "Η φωνή σου" else "Η φωνή: ${person.name}",
            if (person.isSelf) "Διάβασε δυνατά το κείμενο με τον συνηθισμένο σου τόνο." else "Ζήτησε από το πρόσωπο να μιλήσει ή να διαβάσει το κείμενο.",
        )
        AnimatedContent(
            when (state) {
                is LearningState.Listening -> 1
                is LearningState.Learning -> 2
                is LearningState.Done -> 3
                else -> 0
            },
            Modifier.fillMaxWidth(), transitionSpec = { (fadeIn() + scaleIn(spring(0.7f, 300f), 0.92f)) togetherWith (fadeOut() + scaleOut(targetScale = 0.95f)) }, label = "learning",
        ) { shown ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                when (shown) {
                    2 -> {
                        ThinkingNet(Modifier.padding(top = 20.dp).size(150.dp, 88.dp), Ink.Teal, hurry = 1.4f)
                        Text("Μαθαίνω πώς ακούγεται…", Modifier.padding(bottom = 20.dp), style = MaterialTheme.typography.titleMedium, color = Ink.Text)
                    }
                    3 -> {
                        Icon(Glyphs.Check, null, Modifier.padding(top = 14.dp).size(54.dp), tint = Ink.Teal)
                        Text(if (person.isSelf) "Τώρα σε ξέρω" else "Τώρα ξέρω αυτή τη φωνή", style = MaterialTheme.typography.titleLarge, color = Ink.Text)
                        Text("Θα την αναγνωρίζω μόνη μου στις επόμενες συνομιλίες. Η ηχογράφηση δεν κρατήθηκε.", style = MaterialTheme.typography.bodyMedium, color = Ink.Soft, textAlign = TextAlign.Center)
                        InkButton("Ωραία", { close {} }, Modifier.fillMaxWidth())
                    }
                    else -> {
                        Text(
                            TO_READ, Modifier.widthIn(max = 440.dp), style = MaterialTheme.typography.titleMedium.copy(fontFamily = InscriptionFont), color = Ink.PaleGold, textAlign = TextAlign.Center,
                        )
                        Text("Κατά τον Ἀριστοτέλη, Περὶ μνήμης", style = MaterialTheme.typography.labelSmall.copy(fontFamily = InscriptionFont), color = Ink.Faint)
                        if (shown == 1) {
                            val listening = state as? LearningState.Listening
                            Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
                                HearingCell({ listening?.level ?: 0f }, CellMood.Hearing, Modifier.fillMaxSize())
                                Icon(Glyphs.Ear, null, Modifier.size(28.dp), tint = Color.White)
                            }
                            AxonProgress(listening?.fraction ?: 0f, color = Ink.Teal)
                            InkButton("Αρκεί", finish, Modifier.fillMaxWidth(), style = ButtonStyle.Quiet, enabled = (listening?.fraction ?: 0f) > 0.35f)
                        } else {
                            if (state is LearningState.Failed) Text(state.reason, style = MaterialTheme.typography.bodyMedium, color = Ink.Coral, textAlign = TextAlign.Center)
                            InkButton(if (state is LearningState.Failed) "Ξανά" else "Αρχίζω να μιλάω", start, Modifier.fillMaxWidth(), icon = Glyphs.Mic)
                            if (person.sampleCount > 0) {
                                Row(Modifier.fillMaxWidth()) {
                                    SheetAction(
                                        Glyphs.Trash, "Ξέχασε αυτή τη φωνή", { close(forget) }, "Σβήνει ${Format.count(person.sampleCount, "δείγμα", "δείγματα")}", Ink.Coral,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

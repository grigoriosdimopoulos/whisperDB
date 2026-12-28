package com.whisperlm.app.ui.screens.dialogues

import android.os.Build
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Speaker
import com.whisperlm.app.memory.Found
import com.whisperlm.app.processing.Progress
import com.whisperlm.app.processing.Stage
import com.whisperlm.app.ui.brain.BrainMood
import com.whisperlm.app.ui.brain.Region
import com.whisperlm.app.ui.components.AxonProgress
import com.whisperlm.app.ui.components.Engram
import com.whisperlm.app.ui.components.Epigraph
import com.whisperlm.app.ui.components.EpigraphView
import com.whisperlm.app.ui.components.Face
import com.whisperlm.app.ui.components.ForgetSheet
import com.whisperlm.app.ui.components.Format
import com.whisperlm.app.ui.components.Glass
import com.whisperlm.app.ui.components.GlyphButton
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.InkField
import com.whisperlm.app.ui.components.LocalHaptics
import com.whisperlm.app.ui.components.SectionTitle
import com.whisperlm.app.ui.components.touchable
import com.whisperlm.app.ui.navigation.fliesAs
import com.whisperlm.app.ui.fadingAtBars
import com.whisperlm.app.ui.screenPadding
import com.whisperlm.app.ui.screens.hearing.describe
import com.whisperlm.app.ui.theme.Ink
import com.whisperlm.app.ui.theme.InscriptionFont
import com.whisperlm.app.core.text.Phonetics
import kotlinx.coroutines.delay

class DialoguesActions(
    val open: (Long, Long) -> Unit = { _, _ -> },
    val type: (String) -> Unit = {},
    val forget: (Long) -> Unit = {},
    val record: () -> Unit = {},
)

@Composable
fun DialoguesScreen(model: DialoguesModel, selected: Long?, open: (Long, Long) -> Unit, record: () -> Unit) {
    val actions = remember(model, open, record) { DialoguesActions(open, model::type, model::forget, record) }
    DialoguesContent(
        found = model.found.collectAsStateWithLifecycle().value,
        all = model.all.collectAsStateWithLifecycle().value,
        typed = model.typed.collectAsStateWithLifecycle().value,
        progress = model.progress.collectAsStateWithLifecycle().value,
        fading = model.fading.collectAsStateWithLifecycle().value,
        selected = selected,
        actions = actions,
    )
}

@Composable
fun DialoguesContent(
    found: List<Found>?,
    all: List<Dialogue>,
    typed: String,
    progress: Map<Long, Progress>,
    fading: Set<Long>,
    selected: Long?,
    actions: DialoguesActions,
) {
    BrainMood(Region.Hippocampus, dim = 0.48f, activity = if (progress.isNotEmpty()) 0.45f else 0.08f)
    var forget by remember { mutableStateOf<Dialogue?>(null) }
    val list = rememberLazyListState()
    LaunchedEffect(typed) { list.scrollToItem(0) }

    LazyColumn(
        Modifier.fillMaxSize().fadingAtBars(withBar = true), state = list, contentPadding = screenPadding(withBar = true), verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item(key = "title") {
            SectionTitle("ΔΙΑΛΟΓΟΙ", if (all.isEmpty()) "Εδώ ζουν οι συνομιλίες σου" else "${Format.count(all.size, "συνομιλία", "συνομιλίες")} · ${Format.length(all.sumOf { it.durationMs })}")
        }
        if (all.isNotEmpty()) {
            item(key = "search") {
                InkField(
                    typed, actions.type, "Ψάξε λέξεις, πρόσωπα, τίτλους", Modifier.padding(top = 2.dp).widthIn(max = 640.dp), icon = Glyphs.Search,
                    trailing = if (typed.isEmpty()) null else ({ GlyphButton(Glyphs.Close, "Καθάρισμα", { actions.type("") }, tint = Ink.Faint, size = 26.dp, glyphSize = 16.dp) }),
                )
            }
        }
        if (found == null) return@LazyColumn
        if (all.isEmpty()) {
            item(key = "empty") { Empty(actions.record) }
        } else if (found.isEmpty()) {
            item(key = "nothing") {
                Text(
                    "Δεν θυμάμαι τίποτα τέτοιο.", Modifier.padding(top = 60.dp).fillMaxWidth(), style = MaterialTheme.typography.titleLarge, color = Ink.Soft, textAlign = TextAlign.Center,
                )
            }
        }
        var day = Long.MIN_VALUE
        for ((n, item) in found.withIndex()) {
            val dialogue = item.dialogue
            val own = Format.dayKey(dialogue.recordedAt)
            if (typed.isBlank() && own != day) {
                day = own
                item(key = "day $own", contentType = "day") {
                    Text(
                        Format.day(dialogue.recordedAt), Modifier.animateItem().fillMaxWidth().widthIn(max = 640.dp).padding(start = 6.dp, top = if (n == 0) 6.dp else 14.dp),
                        color = Ink.PaleGold.copy(alpha = 0.85f), fontFamily = InscriptionFont, style = MaterialTheme.typography.titleSmall,
                    )
                }
            }
            item(key = dialogue.id, contentType = "dialogue") {
                Dissolving(dialogue.id in fading, Modifier.animateItem().widthIn(max = 640.dp)) {
                    Swipeable({ forget = dialogue }) {
                        DialogueCard(item, typed, progress[dialogue.id], dialogue.id == selected) { actions.open(dialogue.id, item.line?.startMs ?: -1) }
                    }
                }
            }
        }
    }

    forget?.let { dialogue ->
        ForgetSheet(
            "Να ξεχαστεί η συνομιλία «${dialogue.title}»;", "Ο ήχος και ό,τι γράφτηκε από αυτήν θα σβηστούν για πάντα από το κινητό.", { forget = null },
        ) { actions.forget(dialogue.id) }
    }
}

@Composable
private fun Empty(record: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 70.dp, start = 8.dp, end = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(26.dp)) {
        Engram(List(90) { 0.15f + 0.5f * kotlin.math.abs(kotlin.math.sin(it * 0.7f) * kotlin.math.sin(it * 0.13f)) }, listOf(Ink.Violet, Ink.Teal, Ink.Gold), 150.dp, progress = { 0f })
        Text("Καμία ανάμνηση ακόμα", style = MaterialTheme.typography.headlineSmall, color = Ink.Text)
        EpigraphView(Epigraph.Aeschylus)
        InkButton("Κράτησε την πρώτη", record, icon = Glyphs.Mic)
    }
}

/** What is forgotten does not vanish at once: it blurs, darkens and sinks. */
@Composable
private fun Dissolving(gone: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    val t by animateFloatAsState(if (gone) 1f else 0f, tween(DialoguesModel.FADE_MS.toInt(), easing = FastOutLinearInEasing), label = "forget")
    Box(
        modifier.graphicsLayer {
            if (t > 0f) {
                alpha = 1 - t
                scaleX = 1 - 0.08f * t
                scaleY = 1 - 0.22f * t
                translationY = 26.dp.toPx() * t
                if (Build.VERSION.SDK_INT >= 31) renderEffect = BlurEffect(0.1f + 34f * t, 0.1f + 16f * t, TileMode.Decal)
            }
        },
    ) { content() }
}

@Composable
private fun Swipeable(onSwiped: () -> Unit, content: @Composable () -> Unit) {
    val haptics = LocalHaptics.current
    val state = rememberSwipeToDismissBoxState(positionalThreshold = { it * 0.35f })
    LaunchedEffect(state.currentValue) {
        if (state.currentValue == SwipeToDismissBoxValue.EndToStart) {
            haptics.hold()
            onSwiped()
            delay(120)
            state.reset()
        }
    }
    SwipeToDismissBox(
        state, enableDismissFromStartToEnd = false,
        backgroundContent = {
            val pulled = if (state.dismissDirection == SwipeToDismissBoxValue.EndToStart) state.progress.coerceIn(0f, 1f) else 0f
            Row(
                Modifier.fillMaxSize().clip(RoundedCornerShape(24.dp)).graphicsLayer { alpha = (pulled * 3).coerceIn(0f, 1f) }
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, Ink.Coral.copy(alpha = 0.34f)))).padding(end = 26.dp),
                horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Λήθη", color = Ink.Coral, fontFamily = InscriptionFont, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.width(10.dp))
                Icon(Glyphs.Trash, null, Modifier.size(22.dp), tint = Ink.Coral)
            }
        },
    ) { content() }
}

/** The colours of the voices, in order of how much they said. */
fun List<Speaker>.colors(): List<Color> = sortedByDescending { it.speechMs }.map { Ink.voice(it.index) }

@Composable
private fun DialogueCard(item: Found, typed: String, progress: Progress?, selected: Boolean, onClick: () -> Unit) {
    val dialogue = item.dialogue
    val waiting = dialogue.state == DialogueState.Waiting || dialogue.state == DialogueState.Again
    Glass(Modifier.fillMaxWidth(), accent = if (selected) Ink.Gold else Color.White, color = if (selected) Color(0xCC1B1A3C) else Ink.Panel) {
        Row(Modifier.touchable(RoundedCornerShape(24.dp), onClick = onClick).padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Engram(
                dialogue.waveform, if (waiting) listOf(Ink.Teal, Ink.Violet) else dialogue.speakers.colors(), 62.dp, Modifier.fliesAs("engram ${dialogue.id}"),
                progress = if (waiting) ({ progress?.overall ?: 0f }) else null,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(dialogue.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val date = if (typed.isBlank()) "" else "${Format.shortDay(dialogue.recordedAt)}, "
                Text("$date${Format.clock(dialogue.recordedAt)} · ${Format.length(dialogue.durationMs)}", style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
                when {
                    waiting -> {
                        Text(progress.describe(), style = MaterialTheme.typography.bodySmall, color = Ink.Teal)
                        if (progress?.stage == Stage.Voices || progress?.stage == Stage.Words) AxonProgress(progress.overall, color = Ink.Teal, thickness = 3.5.dp)
                    }
                    dialogue.state == DialogueState.Failed -> Text("Δεν κατάφερα να την καταλάβω", style = MaterialTheme.typography.bodySmall, color = Ink.Coral)
                    item.line != null -> Text(highlight(item.line.speakerName, item.line.text, typed), style = MaterialTheme.typography.bodySmall, color = Ink.Soft, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    dialogue.speakers.isEmpty() -> Text("Δεν ξεχώρισα λόγια", style = MaterialTheme.typography.bodySmall, color = Ink.Faint)
                    else -> Voices(dialogue.speakers)
                }
            }
        }
    }
}

@Composable
private fun Voices(speakers: List<Speaker>) {
    if (speakers.isEmpty()) return
    val sorted = speakers.sortedByDescending { it.speechMs }
    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        sorted.take(4).forEachIndexed { i, speaker -> Face(speaker.label.removePrefix("Φωνή "), speaker.photoPath, Ink.voice(speaker.index), 24.dp, Modifier.offset(x = (-5 * i).dp)) }
        Text(
            sorted.take(3).joinToString(", ") { if (it.isSelf) "εσύ" else it.label } + if (sorted.size > 3) " +${sorted.size - 3}" else "",
            Modifier.padding(start = (9 - 5 * (sorted.size.coerceAtMost(4) - 1)).coerceAtLeast(0).dp), style = MaterialTheme.typography.bodySmall, color = Ink.Soft, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The quoted line, starting shortly before the word that was looked for, which is lit. */
private fun highlight(speaker: String, text: String, typed: String) = buildAnnotatedString {
    withStyle(SpanStyle(color = Ink.Text)) { append("$speaker: ") }
    val key = Phonetics.plain(typed.trim())
    val stems = Phonetics.words(typed).map(Phonetics::stem).toSet()
    // The letters keep their places only when nothing was taken apart, which is the case for composed text.
    val plain = Phonetics.plain(text)
    val ranges = ArrayList<IntRange>()
    if (plain.length == text.length && key.isNotEmpty() && key in plain) {
        val at = plain.indexOf(key)
        ranges += at until at + key.length
    } else {
        Regex("[\\p{L}\\p{N}]+").findAll(text).filter { Phonetics.stem(it.value) in stems }.forEach { ranges += it.range }
    }
    val from = ranges.firstOrNull()?.first?.let { first -> if (first < 40) 0 else text.lastIndexOf(' ', first - 24).coerceAtLeast(0) } ?: 0
    if (from > 0) append("…")
    var at = from
    for (range in ranges) {
        if (range.first < at) continue
        append(text.substring(at, range.first))
        withStyle(SpanStyle(color = Ink.Gold, fontWeight = FontWeight.SemiBold)) { append(text.substring(range.first, range.last + 1)) }
        at = range.last + 1
    }
    append(text.substring(at))
}

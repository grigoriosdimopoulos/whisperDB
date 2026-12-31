package com.whisperlm.app.ui.screens.dialogue

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import com.whisperlm.app.core.audio.PlaybackState
import com.whisperlm.app.core.inWords
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Line
import com.whisperlm.app.domain.Person
import com.whisperlm.app.domain.Speaker
import com.whisperlm.app.ml.models.ModelStore
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.processing.Processor
import com.whisperlm.app.processing.Progress
import com.whisperlm.app.processing.Stage
import com.whisperlm.app.ui.LocalFrame
import com.whisperlm.app.ui.ScreenEdge
import com.whisperlm.app.ui.brain.BrainMood
import com.whisperlm.app.ui.brain.LocalBrain
import com.whisperlm.app.ui.brain.Region
import com.whisperlm.app.ui.components.AxonProgress
import com.whisperlm.app.ui.components.ButtonStyle
import com.whisperlm.app.ui.components.Engram
import com.whisperlm.app.ui.components.Face
import com.whisperlm.app.ui.components.ForgetSheet
import com.whisperlm.app.ui.components.Format
import com.whisperlm.app.ui.components.Glass
import com.whisperlm.app.ui.components.GlyphButton
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.InkChip
import com.whisperlm.app.ui.components.InkSheet
import com.whisperlm.app.ui.components.LocalHaptics
import com.whisperlm.app.ui.components.LocalMessages
import com.whisperlm.app.ui.components.SheetAction
import com.whisperlm.app.ui.components.SheetTitle
import com.whisperlm.app.ui.components.SignalTrack
import com.whisperlm.app.ui.components.ThinkingNet
import com.whisperlm.app.ui.components.fadingEdges
import com.whisperlm.app.ui.components.halo
import com.whisperlm.app.ui.components.lerpColor
import com.whisperlm.app.ui.components.touchable
import com.whisperlm.app.ui.navigation.fliesAs
import com.whisperlm.app.ui.screens.dialogues.colors
import com.whisperlm.app.ui.screens.hearing.describe
import com.whisperlm.app.ui.theme.Ink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class DialogueView(
    val dialogue: Dialogue,
    val lines: List<Line> = emptyList(),
    val progress: Progress? = null,
    val error: String? = null,
    val guesses: Map<Int, Person> = emptyMap(),
    val known: List<Person> = emptyList(),
    /** The hearing model that is given all of a recording knows the language that is spoken. */
    val sharpKnows: Boolean = true,
    /** What the hearing model in use is called, when there is one, and those that listen along with it. */
    val hearsWith: List<String> = emptyList(),
)

class DialogueActions(
    val back: (() -> Unit)? = {},
    val toggle: () -> Unit = {},
    val seek: (Long) -> Unit = {},
    val play: (Long, Long?) -> Unit = { _, _ -> },
    val speed: (Float) -> Unit = {},
    val name: (Int, String) -> Unit = { _, _ -> },
    val assign: (Int, Long?) -> Unit = { _, _ -> },
    val edit: (Long, String) -> Unit = { _, _ -> },
    val move: (Long, Int) -> Unit = { _, _ -> },
    val rename: (String, Long) -> Unit = { _, _ -> },
    val listenAgain: () -> Unit = {},
    val summarize: () -> Unit = {},
    val share: () -> Unit = {},
    val export: () -> Unit = {},
    val forget: () -> Unit = {},
    val openPerson: (Long) -> Unit = {},
)

/**
 * @param at where to begin, from a search or an answer; negative for the beginning
 * @param back null when the list is still visible next to it
 */
@Composable
fun DialogueScreen(model: DialogueModel, at: Long, back: (() -> Unit)?, onGone: () -> Unit, openOracle: () -> Unit, openPerson: (Long) -> Unit) {
    val context = LocalContext.current
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val dialogue by model.dialogue.collectAsStateWithLifecycle()
    val lines by model.lines.collectAsStateWithLifecycle()
    val playback = model.playback.collectAsStateWithLifecycle()
    LaunchedEffect(model) { model.load() }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { target ->
        if (target != null) {
            scope.launch {
                try {
                    model.exportSound(target)
                    messages.show("Ο ήχος αποθηκεύτηκε", Glyphs.Check)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    messages.show(e.inWords("Δεν αποθηκεύτηκε."), Glyphs.Warning)
                }
            }
        }
    }
    val gone by rememberUpdatedState(onGone)
    val actions = remember(model, back) {
        DialogueActions(
            back = back,
            toggle = model::toggle,
            seek = model::seek,
            play = model::play,
            speed = model::setSpeed,
            name = model::name,
            assign = model::assign,
            edit = model::edit,
            move = model::move,
            rename = model::rename,
            listenAgain = model::listenAgain,
            summarize = {
                model.pause()
                model.summarize()
                openOracle()
            },
            share = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, model.dialogue.value?.title).putExtra(Intent.EXTRA_TEXT, model.asText())
                context.startActivity(Intent.createChooser(send, null))
            },
            export = { export.launch("${model.dialogue.value?.title.orEmpty().replace(Regex("[\\\\/:*?\"<>|]"), " ").trim()}.wav") },
            forget = { model.forget { gone() } },
            openPerson = openPerson,
        )
    }
    val shown = dialogue
    if (shown == null) {
        // An old answer may still lead to a conversation that has been deleted since.
        LeaveWhenMissing(model.missing.collectAsStateWithLifecycle().value) {
            if (!model.deleting.value) {
                messages.show("Αυτή η συνομιλία έχει ξεχαστεί", Glyphs.Info)
                gone()
            }
        }
        return
    }
    DialogueContent(
        DialogueView(
            shown, lines.orEmpty(), model.progress.collectAsStateWithLifecycle().value, model.error.collectAsStateWithLifecycle().value,
            model.guesses.collectAsStateWithLifecycle().value, model.known.collectAsStateWithLifecycle().value,
            model.sharpKnows.collectAsStateWithLifecycle().value, model.hearsWith.collectAsStateWithLifecycle().value,
        ),
        playback, if (lines == null) null else at, actions, model.place,
    )
}

/** Nothing leaves only because the database takes its time, as it does right after the start of a busy phone. */
@Composable
internal fun LeaveWhenMissing(missing: Boolean, leave: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val go by rememberUpdatedState(leave)
    LaunchedEffect(lifecycle, missing) {
        // A step back is only possible once the way in has ended.
        if (missing) lifecycle.withResumed { go() }
    }
}

/** @param at null while the lines are still being loaded */
@Composable
fun DialogueContent(view: DialogueView, playback: State<PlaybackState>, at: Long?, actions: DialogueActions, place: ReadingPlace = remember { ReadingPlace() }) {
    val dialogue = view.dialogue
    val ready = dialogue.state.hasText
    val playing by remember { derivedStateOf { playback.value.playing } }
    val brain = LocalBrain.current
    val haptics = LocalHaptics.current
    BrainMood(Region.Hippocampus, dim = 0.58f, activity = if (view.progress != null) 0.7f else if (playing) 0.4f else 0.08f)

    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf(false) }
    var again by remember { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf<Int?>(null) }
    var line by remember { mutableStateOf<Line?>(null) }

    val speakers = remember(dialogue.speakers) { dialogue.speakers.associateBy { it.index } }
    val lines = view.lines
    val list = rememberLazyListState(place.item, place.offset)
    LaunchedEffect(list) {
        snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }.collect { (item, offset) ->
            place.item = item
            place.offset = offset
        }
    }

    // The lines that are being spoken: more than one where people talk at the same time. The page follows the last of them.
    val spoken by remember(lines) {
        derivedStateOf {
            val ms = playback.value.positionMs
            val last = if (ms <= 0 && !playback.value.playing) -1 else lines.indexOfLast { it.startMs <= ms + 60 }
            (maxOf(0, last - 20)..last).filter { it == last || lines[it].endMs > ms }
        }
    }
    val current = spoken.lastOrNull() ?: -1
    val density = LocalDensity.current
    // The way back and the title come before the first line, and sometimes a piece of news.
    val news = dialogue.state != DialogueState.Ready || view.error != null
    val above = if (news) 3 else 2
    // A search or an answer leads to its line.
    var arrived by rememberSaveable { mutableStateOf(place.arrived) }
    LaunchedEffect(at, lines.isEmpty()) {
        if (at == null || at == arrived || lines.isEmpty()) return@LaunchedEffect
        arrived = at
        place.arrived = at
        if (at < 0) return@LaunchedEffect
        val target = lines.indexOfLast { it.startMs <= at }.coerceAtLeast(0)
        delay(350)
        list.animateScrollToItem(target + above, -with(density) { 120.dp.roundToPx() })
        actions.seek(lines[target].startMs)
    }
    // The page follows the voice, unless a finger is on it.
    LaunchedEffect(current, playing) {
        if (!playing || current < 0 || list.isScrollInProgress) return@LaunchedEffect
        if (current % 2 == 0) brain.spark(1)
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == current + above }
        val height = list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset
        if (item == null) list.animateScrollToItem(current + above, -height / 3) else if (item.offset + item.size > height * 0.72f || item.offset < height * 0.10f) list.animateScrollBy(item.offset - height * 0.33f, spring(1f, 60f))
    }

    // Once the title has left the screen, a small one takes its place, and the way back with it.
    val pinned by remember { derivedStateOf { list.firstVisibleItemIndex > 1 || (list.firstVisibleItemIndex == 1 && list.firstVisibleItemScrollOffset > with(density) { 70.dp.roundToPx() }) } }
    val clock = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val scope = rememberCoroutineScope()

    Box(Modifier.fillMaxSize()) {
        val under by animateDpAsState(if (pinned) PINNED else 0.dp, label = "under")
        LazyColumn(
            Modifier.fillMaxSize().fadingEdges(top = clock + 10.dp + under, topGone = clock * 0.6f + under * 0.7f, bottom = 0.dp),
            state = list, horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(start = ScreenEdge, end = ScreenEdge, bottom = 210.dp),
        ) {
            item(key = "top") {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (actions.back != null) GlyphButton(Glyphs.Back, "Πίσω", actions.back, Modifier.padding(end = 4.dp))
                    Spacer(Modifier.weight(1f))
                    if (ready && lines.isNotEmpty()) GlyphButton(Glyphs.Share, "Κοινοποίηση κειμένου", actions.share, tint = Ink.Soft)
                    GlyphButton(Glyphs.Edit, "Μετονομασία", { renaming = true }, tint = Ink.Soft)
                    GlyphButton(Glyphs.More, "Περισσότερα", { menu = true }, tint = Ink.Soft)
                }
            }
            item(key = "title") { Title(view, actions) { naming = it } }
            if (news) {
                item(key = "state") {
                    // Listened to the end and found no words: that is an answer, not a failure.
                    val nothing = view.error == Processor.NOT_A_WORD
                    if (dialogue.state != DialogueState.Ready) Unfinished(view, actions) else Glass(Modifier.fillMaxWidth().widthIn(max = 720.dp), accent = if (nothing) Ink.Gold else Ink.Coral) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(if (nothing) "Την άκουσα ξανά και δεν ξεχώρισα λόγια" else "Δεν κατάφερα να την ξανακούσω", style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                            Text(if (nothing) "Κράτησα το κείμενο που είχα." else "${view.error} Κράτησα το κείμενο που είχα.", style = MaterialTheme.typography.bodySmall, color = Ink.Soft)
                        }
                    }
                }
            }
            if (dialogue.state == DialogueState.Ready && lines.isEmpty() && at != null) {
                item(key = "silence") { Wordless(dialogue, view.sharpKnows, actions) }
            }
            if (ready) {
                itemsIndexed(lines, key = { _, l -> l.id }, contentType = { _, _ -> "line" }) { i, item ->
                    val first = i == 0 || lines[i - 1].speaker != item.speaker
                    Spoken(
                        item, speakers[item.speaker], first, active = i in spoken, playback = playback, modifier = Modifier.widthIn(max = 720.dp),
                        onClick = {
                            haptics.tick()
                            actions.play(item.startMs, null)
                        },
                        onHold = { line = item }, onName = { naming = item.speaker },
                    )
                }
            }
        }

        AnimatedVisibility(pinned, Modifier.align(Alignment.TopCenter), enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut()) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().height(PINNED).padding(horizontal = ScreenEdge), verticalAlignment = Alignment.CenterVertically) {
                if (actions.back != null) GlyphButton(Glyphs.Back, "Πίσω", actions.back)
                Row(
                    Modifier.weight(1f).touchable(RoundedCornerShape(20.dp), "Στην αρχή") { scope.launch { list.animateScrollToItem(0) } }.padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Engram(dialogue.waveform, dialogue.speakers.colors(), 34.dp)
                    Text(dialogue.title, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleSmall, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                GlyphButton(Glyphs.More, "Περισσότερα", { menu = true }, tint = Ink.Soft)
            }
        }

        if (dialogue.audioFile != null) {
            PlayerBar(dialogue, lines, playback, actions, Modifier.align(Alignment.BottomCenter))
        }
    }

    if (menu) {
        InkSheet({ menu = false }) { close ->
            SheetTitle(dialogue.title)
            Column {
                if (ready && lines.isNotEmpty()) {
                    SheetAction(Glyphs.Oracle, "Σύνοψη από τη Μνημοσύνη", { close(actions.summarize) })
                    SheetAction(Glyphs.Share, "Κοινοποίηση κειμένου", { close(actions.share) })
                }
                if (dialogue.audioFile != null) SheetAction(Glyphs.Import, "Αποθήκευση ήχου σε αρχείο", { close(actions.export) })
                SheetAction(Glyphs.Edit, "Τίτλος και ημερομηνία", { close { renaming = true } })
                if (dialogue.audioFile != null && (dialogue.state == DialogueState.Ready || dialogue.state == DialogueState.Failed)) {
                    SheetAction(Glyphs.Again, "Άκουσέ την ξανά", { close { again = true } }, againWith(view.hearsWith))
                }
                SheetAction(Glyphs.Trash, "Λήθη", { close { forgetting = true } }, "Διαγραφή της συνομιλίας", Ink.Coral)
            }
        }
    }
    if (renaming) RenameSheet(dialogue, { renaming = false }, actions.rename)
    if (forgetting) {
        ForgetSheet("Να ξεχαστεί η συνομιλία «${dialogue.title}»;", "Ο ήχος και ό,τι γράφτηκε από αυτήν θα σβηστούν για πάντα από το κινητό.", { forgetting = false }, onForget = actions.forget)
    }
    if (again) {
        InkSheet({ again = false }) { close ->
            SheetTitle(
                "Να την ακούσω από την αρχή;",
                willListen(view.hearsWith) + "Οι διορθώσεις που έκανες στο κείμενο θα αντικατασταθούν. Τα ονόματα των φωνών μένουν.",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                InkButton("Άκυρο", { close {} }, Modifier.weight(1f), style = ButtonStyle.Quiet)
                InkButton("Άκου", { close(actions.listenAgain) }, Modifier.weight(1f), icon = Glyphs.Ear)
            }
        }
    }
    naming?.let { index ->
        val speaker = speakers[index]
        if (speaker != null) {
            NameSheet(speaker, view, { naming = null }, actions, onSample = { lines.filter { it.speaker == index }.maxByOrNull { it.endMs - it.startMs }?.let { actions.play(it.startMs, it.endMs) } })
        }
    }
    line?.let { chosen -> LineSheet(chosen, dialogue.speakers, { line = null }, actions) }
}

private val PINNED = 52.dp

@Composable
private fun Title(view: DialogueView, actions: DialogueActions, onName: (Int) -> Unit) {
    val dialogue = view.dialogue
    val waiting = dialogue.state == DialogueState.Waiting
    Column(Modifier.fillMaxWidth().widthIn(max = 720.dp).padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Engram(
                dialogue.waveform, if (waiting) listOf(Ink.Teal, Ink.Violet) else dialogue.speakers.colors(), 92.dp, Modifier.fliesAs("engram ${dialogue.id}"),
                progress = if (waiting) ({ view.progress?.overall ?: 0f }) else null, alive = !waiting,
            )
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(dialogue.title, style = MaterialTheme.typography.headlineSmall, color = Ink.Text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(
                    "${Format.day(dialogue.recordedAt)}, ${Format.clock(dialogue.recordedAt)}\n${Format.length(dialogue.durationMs)}",
                    style = MaterialTheme.typography.bodySmall, color = Ink.Soft,
                )
            }
        }
        if (dialogue.speakers.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (speaker in dialogue.speakers) {
                    val guess = view.guesses[speaker.index]
                    InkChip(
                        when {
                            speaker.isSelf -> "${speaker.label} (εσύ)"
                            guess != null -> "Μήπως: ${guess.name};"
                            else -> speaker.label
                        },
                        accent = Ink.voice(speaker.index), selected = speaker.name != null || guess != null,
                        leading = { Face(speaker.label.removePrefix("Φωνή "), speaker.photoPath, Ink.voice(speaker.index), 26.dp) },
                    ) { onName(speaker.index) }
                }
                if (view.lines.isNotEmpty()) InkChip("Σύνοψη", icon = Glyphs.Oracle, onClick = actions.summarize)
            }
            if (dialogue.speakers.any { it.name == null }) {
                Text("Άγγιξε μια φωνή για να της δώσεις όνομα. Θα τη θυμάμαι την επόμενη φορά.", style = MaterialTheme.typography.bodySmall, color = Ink.Faint)
            }
            if (view.lines.any { it.doubtful.isNotEmpty() }) {
                Text("Όσες λέξεις έχουν τελείες από κάτω δεν τις άκουσα καθαρά. Κράτα πατημένη μια φράση για να τη διορθώσεις.", style = MaterialTheme.typography.bodySmall, color = Ink.Faint)
            }
            if (view.lines.isNotEmpty() && dialogue.heard?.noisy == true) {
                Text("Ο θόρυβος εδώ είναι σχεδόν όσο δυνατός όσο οι φωνές: το κείμενο έχει περισσότερα λάθη απ' ό,τι συνήθως.", style = MaterialTheme.typography.bodySmall, color = Ink.Faint)
            }
        }
        if (view.lines.isNotEmpty()) for (fact in listOfNotNull(workOf(dialogue), standIn(dialogue), councilOf(dialogue))) Text(fact, style = MaterialTheme.typography.labelSmall, color = Ink.Faint)
    }
}

/**
 * Which hearing model wrote a conversation down and how long that took on this phone, since the version
 * that measures it: for whoever compares two models. A time is rounded up to whole seconds: no work takes none.
 */
internal fun workOf(dialogue: Dialogue): String? {
    val heard = dialogue.heard?.takeIf { it.wordsMs > 0 && dialogue.ear.isNotEmpty() } ?: return null
    val words = "Γράφτηκε με το ${Recommended.title(dialogue.ear)} σε ${Format.time(heard.wordsMs + 999)}"
    return if (heard.voicesMs > 0) "$words · οι φωνές ξεχωρίστηκαν σε ${Format.time(heard.voicesMs + 999)}" else words
}

/** Another hearing model listened first and gave nothing, although it works: then a second one wrote the text. */
internal fun standIn(dialogue: Dialogue): String? =
    dialogue.heard?.inVain?.takeIf { it > 0 }?.let { "Πρώτα την άκουσε το ${Recommended.title(it)} και δεν έγραψε ούτε λέξη" }

private fun named(ears: List<String>) = if (ears.size < 2) "το ${ears.first()}" else "το ${ears.dropLast(1).joinToString(", το ")} και το ${ears.last()}"

/** Who listens when somebody asks for a conversation again, as the menu says it. */
internal fun againWith(ears: List<String>): String = when (ears.size) {
    0 -> "Για παράδειγμα με καλύτερο μοντέλο ακοής"
    1 -> "Με ${named(ears)}, που είναι τώρα σε χρήση"
    else -> "Με ${named(ears)}, που ακούν μαζί"
}

/** The same as a sentence before the question whether to do it, or nothing when nobody can be promised. */
internal fun willListen(ears: List<String>): String = when (ears.size) {
    0 -> ""
    1 -> "Θα την ακούσει ${named(ears)}. "
    else -> "Θα την ακούσουν ${named(ears)}, το ένα μετά το άλλο. "
}

/** Who else had a say in the text, and in how many places something else stands because of them. */
internal fun councilOf(dialogue: Dialogue): String? {
    val heard = dialogue.heard?.takeIf { it.along > 0 || it.judged } ?: return null
    val ears = if (heard.along > 0) Format.count(heard.along, "άλλο μοντέλο ακοής", "άλλα μοντέλα ακοής") else null
    val who = listOfNotNull(ears, if (heard.judged) "ο νους" else null).joinToString(" και ")
    val what = if (heard.settled == 0) "δεν άλλαξε τίποτα" else if (heard.settled == 1) "άλλαξε 1 σημείο" else "άλλαξαν ${heard.settled} σημεία"
    return "Για τα αμφίβολα ρωτήθηκαν: $who · $what"
}

/** The hearing model that listened to a conversation out of which no words came, if it was given anything to listen to. */
internal fun listenerOf(dialogue: Dialogue): String? =
    dialogue.heard?.takeIf { it.listenedMs >= 1_000 && dialogue.ear.isNotEmpty() }?.let { "Την άκουσε το ${Recommended.title(dialogue.ear)}" }

/** A conversation out of which no words came: what was done with its sound, and a way to try again. */
@Composable
private fun Wordless(dialogue: Dialogue, sharpKnows: Boolean, actions: DialogueActions) {
    val words = remember(dialogue.heard, dialogue.ear, sharpKnows) { NoWords.about(dialogue.heard, ModelStore.wasSharp(dialogue.ear), sharpKnows) }
    Glass(Modifier.fillMaxWidth().widthIn(max = 720.dp).padding(top = 22.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(words.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text)
            Text(words.body, style = MaterialTheme.typography.bodyMedium, color = Ink.Soft)
            words.detail?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Ink.Faint) }
            listenerOf(dialogue)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Ink.Faint) }
            if (dialogue.audioFile != null) InkButton("Άκουσέ την ξανά", actions.listenAgain, Modifier.padding(top = 4.dp), icon = Glyphs.Again)
        }
    }
}

/** A conversation that is not understood yet: how far it is, and the lines as they come. */
@Composable
private fun Unfinished(view: DialogueView, actions: DialogueActions) {
    Column(Modifier.fillMaxWidth().widthIn(max = 720.dp).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (view.dialogue.state == DialogueState.Failed) {
            Glass(Modifier.fillMaxWidth(), accent = Ink.Coral) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Δεν κατάφερα να την καταλάβω", style = MaterialTheme.typography.titleMedium, color = Ink.Text)
                    Text(view.error ?: "Κάτι διέκοψε την επεξεργασία. Ο ήχος είναι ασφαλής.", style = MaterialTheme.typography.bodyMedium, color = Ink.Soft)
                    InkButton("Δοκίμασε ξανά", actions.listenAgain, icon = Glyphs.Again)
                }
            }
            return
        }
        val progress = view.progress
        // A second hearing of what has a text. Without one, the words are shown as they come, as the first time.
        val old = view.dialogue.state == DialogueState.Again && view.lines.isNotEmpty()
        Glass(Modifier.fillMaxWidth(), accent = Ink.Teal) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ThinkingNet(Modifier.size(62.dp, 36.dp), Ink.Teal)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        AnimatedContent(progress?.stage, transitionSpec = { (slideInVertically { it / 2 } + fadeIn()) togetherWith (slideOutVertically { -it / 2 } + fadeOut()) }, label = "stage") { stage ->
                            Text(if (stage == progress?.stage) progress.describe() else "", style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                        }
                        val voices = progress?.voices ?: 0
                        Text(
                            when {
                                progress?.stage == Stage.NeedsModel -> "Πρόσθεσε ένα μοντέλο ακοής στο Εργαστήριον"
                                progress?.trying == true && progress.untried -> "Το ${progress.ear} δεν έχει δείξει ακόμα ότι δουλεύει σε αυτό το κινητό. Του δίνω πρώτα τρεις έτοιμες προτάσεις, μισό λεπτό δουλειά."
                                progress?.trying == true -> "Το ${progress.ear} δεν έγραψε ούτε λέξη. Του δίνω τρεις έτοιμες προτάσεις, να δω αν δουλεύει σε αυτό το κινητό."
                                progress?.along != null -> "Το κείμενο γράφτηκε. Για όσα έμειναν αμφίβολα ακούει και το ${progress.along}."
                                progress?.judging == true -> "Το κείμενο γράφτηκε. Όπου μια φράση ακούγεται με δύο τρόπους, ο νους λέει ποιος βγάζει νόημα."
                                progress?.after != null -> "Το ${progress.after} δεν έγραψε τίποτα. Τώρα την ακούει το ${progress.ear}."
                                progress?.instead != null -> "Το ${progress.instead} δεν πέρασε τη δοκιμή σε αυτό το κινητό. Τη συνομιλία την ακούει το ${progress.ear}."
                                old -> "Το κείμενο από κάτω είναι το παλιό. Θα το αλλάξω όταν τελειώσω."
                                progress?.again == true -> "Με την πρώτη δεν ξεχώρισα λόγια. Τώρα ακούω κάθε δευτερόλεπτό της."
                                voices > 1 && progress?.stage == Stage.Voices -> "Άκουσα $voices φωνές. Τις χωρίζω όπου μιλάνε μαζί. Μπορείς να φύγεις από εδώ, συνεχίζω."
                                voices > 0 -> "Άκουσα ${Format.count(voices, "φωνή", "φωνές")}. Μπορείς να φύγεις από εδώ, συνεχίζω."
                                else -> "Μπορείς να φύγεις από εδώ, συνεχίζω."
                            },
                            style = MaterialTheme.typography.bodySmall, color = Ink.Soft,
                        )
                    }
                }
                if (progress != null && progress.stage != Stage.NeedsModel) AxonProgress(progress.overall, color = Ink.Teal, thickness = 5.dp)
            }
        }
        if (old) return
        // Words appear while they are understood; the newest is at the top, where the eyes are.
        for (line in progress?.lines.orEmpty().takeLast(12).asReversed()) {
            androidx.compose.runtime.key(line.startMs, line.speaker) {
                Text(line.text, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyLarge, color = lerpColor(Ink.voice(line.speaker), Color.White, 0.55f))
            }
        }
    }
}

@Composable
private fun Spoken(
    line: Line, speaker: Speaker?, first: Boolean, active: Boolean, playback: State<PlaybackState>, modifier: Modifier,
    onClick: () -> Unit, onHold: () -> Unit, onName: () -> Unit,
) {
    val color = Ink.voice(line.speaker)
    val lit by animateFloatAsState(if (active) 1f else 0f, spring(1f, 250f), label = "lit")
    Column(modifier.fillMaxWidth().padding(top = if (first) 14.dp else 0.dp)) {
        if (first) {
            Row(Modifier.touchable(CircleShape, "Όνομα της φωνής", onClick = onName).padding(end = 10.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Face(speaker?.label?.removePrefix("Φωνή ") ?: "·", speaker?.photoPath, color, 30.dp, level = { lit * 0.5f })
                Text(speaker?.label ?: "—", Modifier.padding(start = 9.dp), style = MaterialTheme.typography.titleSmall, color = lerpColor(color, Color.White, 0.25f))
                Text(Format.time(line.startMs), Modifier.padding(start = 9.dp), style = MaterialTheme.typography.labelSmall, color = Ink.Faint)
            }
        }
        var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
        val written = remember(line) {
            buildAnnotatedString {
                append(line.text)
                for (word in line.doubtful) addStyle(SpanStyle(Ink.Soft), word.first, word.last + 1)
            }
        }
        Text(
            written, style = MaterialTheme.typography.bodyLarge, color = lerpColor(Color(0xFFD5D2EC), Color.White, lit), onTextLayout = { layout = it },
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (lit <= 0.01f) return@drawBehind
                    val inset = 30.dp.toPx()
                    drawRoundRect(Brush.horizontalGradient(listOf(color.copy(alpha = 0.20f * lit), Color.Transparent)), Offset(inset, 0f), Size(size.width - inset, size.height), CornerRadius(12.dp.toPx()))
                }
                .drawBehind {
                    // The thread of the voice; while it speaks a light runs down along it.
                    val x = 15.dp.toPx()
                    drawLine(color.copy(alpha = 0.28f + 0.5f * lit), Offset(x, 0f), Offset(x, size.height), 1.6.dp.toPx())
                    if (active) {
                        val t = ((playback.value.positionMs - line.startMs) / (line.endMs - line.startMs).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                        halo(Offset(x, size.height * t), 11.dp.toPx(), color)
                        drawCircle(Color.White, 2.4.dp.toPx(), Offset(x, size.height * t))
                    }
                }
                .touchable(RoundedCornerShape(12.dp), "Άκου από εδώ", glow = color, onLongClick = onHold, longLabel = "Διόρθωση", onClick = onClick)
                .padding(start = 39.dp, end = 8.dp, top = 5.dp, bottom = 5.dp)
                .drawWithContent {
                    drawContent()
                    val text = layout ?: return@drawWithContent
                    for (word in line.doubtful) drawDots(text, word)
                    // Words already spoken take the colour of the voice.
                    if (!active) return@drawWithContent
                    val end = line.saidUntil(playback.value.positionMs)
                    if (end > 0) clipPath(text.getPathForRange(0, end)) { drawText(text, lerpColor(color, Color.White, 0.30f)) }
                },
        )
    }
}

/** Dots under a word that was not heard clearly. */
private fun DrawScope.drawDots(text: TextLayoutResult, word: IntRange) {
    if (word.last >= text.layoutInput.text.length) return // the line has just been corrected
    val from = text.getLineForOffset(word.first)
    val to = text.getLineForOffset(word.last)
    for (row in from..to) {
        val left = if (row == from) text.getBoundingBox(word.first).left else text.getLineLeft(row)
        val right = if (row == to) text.getBoundingBox(word.last).right else text.getLineRight(row)
        val y = text.getLineBaseline(row) + 5.dp.toPx()
        val gap = 4.4.dp.toPx()
        var x = left + 1.dp.toPx()
        while (x < right) {
            drawCircle(Ink.Coral, 0.95.dp.toPx(), Offset(x, y), 0.9f)
            x += gap
        }
    }
}

@Composable
private fun PlayerBar(dialogue: Dialogue, lines: List<Line>, playback: State<PlaybackState>, actions: DialogueActions, modifier: Modifier) {
    val playing by remember { derivedStateOf { playback.value.playing } }
    val speed by remember { derivedStateOf { playback.value.speed } }
    val seconds by remember { derivedStateOf { playback.value.positionMs / 1000 } }
    val failed by remember { derivedStateOf { playback.value.failed } }
    val duration = dialogue.durationMs.coerceAtLeast(1)
    // Who speaks at every point of the track.
    val voices = remember(lines, duration) {
        IntArray(200) { i ->
            val ms = duration * i / 200
            (lines.lastOrNull { it.startMs <= ms } ?: lines.firstOrNull())?.speaker ?: 0
        }
    }
    val shape = RoundedCornerShape(30.dp)
    Box(
        modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Ink.Void.copy(alpha = 0.85f))))
            .navigationBarsPadding().padding(horizontal = 12.dp).padding(top = 34.dp, bottom = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Glass(Modifier.fillMaxWidth().widthIn(max = 640.dp), shape = shape, color = Ink.PanelStrong) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                SignalTrack(
                    dialogue.waveform, { playback.value.positionMs / duration.toFloat() }, { actions.seek((it * duration).toLong()) }, Modifier.fillMaxWidth().height(46.dp),
                    colorAt = { if (lines.isEmpty()) Ink.Teal else Ink.voice(voices[(it * 200).toInt().coerceIn(0, 199)]) },
                )
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (failed) {
                        Text("Ο ήχος δεν ανοίγει", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Ink.Coral)
                    } else {
                        Column(Modifier.weight(1f)) {
                            Text(Format.time(seconds * 1000), style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = Ink.Text, maxLines = 1, softWrap = false)
                            Text("από ${Format.time(duration)}", style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = Ink.Faint, maxLines = 1, softWrap = false)
                        }
                    }
                    GlyphButton(Glyphs.Back10, "Δέκα δευτερόλεπτα πίσω", { actions.seek(playback.value.positionMs - 10_000) }, tint = Ink.Soft, glyphSize = 25.dp)
                    Box(
                        Modifier.padding(horizontal = 6.dp).size(54.dp).touchable(CircleShape, onClick = actions.toggle)
                            .background(Brush.verticalGradient(listOf(Ink.Gold.copy(alpha = 0.42f), Ink.Gold.copy(alpha = 0.16f))))
                            .border(1.2.dp, Ink.Gold.copy(alpha = 0.85f), CircleShape).semantics { contentDescription = if (playing) "Παύση" else "Αναπαραγωγή" },
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedContent(playing, transitionSpec = { (scaleIn() + fadeIn()) togetherWith (scaleOut() + fadeOut()) }, label = "play") {
                            Icon(if (it) Glyphs.Pause else Glyphs.Play, null, Modifier.size(25.dp), tint = Ink.PaleGold)
                        }
                    }
                    GlyphButton(Glyphs.Forward10, "Δέκα δευτερόλεπτα μπροστά", { actions.seek((playback.value.positionMs + 10_000).coerceAtMost(duration)) }, tint = Ink.Soft, glyphSize = 25.dp)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        InkChip(SPEEDS.first { it.first == speed }.second, selected = speed != 1f) {
                            actions.speed(SPEEDS[(SPEEDS.indexOfFirst { it.first == speed } + 1) % SPEEDS.size].first)
                        }
                    }
                }
            }
        }
    }
}

private val SPEEDS = listOf(1f to "1×", 1.25f to "1,25×", 1.5f to "1,5×", 2f to "2×", 0.75f to "0,75×")

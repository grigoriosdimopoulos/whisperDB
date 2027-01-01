package com.whisperlm.app.ui.screens.oracle

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whisperlm.app.domain.ChatMessage
import com.whisperlm.app.domain.ChatRole
import com.whisperlm.app.domain.Source
import com.whisperlm.app.memory.Council
import com.whisperlm.app.memory.Thinking
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.llm.LlmStats
import com.whisperlm.app.ui.LocalCurtain
import com.whisperlm.app.ui.LocalFrame
import com.whisperlm.app.ui.ScreenEdge
import com.whisperlm.app.ui.brain.BrainMood
import com.whisperlm.app.ui.brain.LocalBrain
import com.whisperlm.app.ui.brain.Region
import com.whisperlm.app.ui.components.AxonProgress
import com.whisperlm.app.ui.components.ButtonStyle
import com.whisperlm.app.ui.components.Epigraph
import com.whisperlm.app.ui.components.EpigraphView
import com.whisperlm.app.ui.components.FlowingText
import com.whisperlm.app.ui.components.ForgetSheet
import com.whisperlm.app.ui.components.fadingEdges
import com.whisperlm.app.ui.components.Format
import com.whisperlm.app.ui.components.Glass
import com.whisperlm.app.ui.components.GlyphButton
import com.whisperlm.app.ui.components.Glyphs
import com.whisperlm.app.ui.components.InkButton
import com.whisperlm.app.ui.components.InkChip
import com.whisperlm.app.ui.components.InkField
import com.whisperlm.app.ui.components.InkSheet
import com.whisperlm.app.ui.components.LocalHaptics
import com.whisperlm.app.ui.components.LocalMessages
import com.whisperlm.app.ui.components.SectionTitle
import com.whisperlm.app.ui.components.SheetTitle
import com.whisperlm.app.ui.components.ThinkingNet
import com.whisperlm.app.ui.components.halo
import com.whisperlm.app.ui.components.richText
import com.whisperlm.app.ui.components.touchable
import com.whisperlm.app.ui.landingPlace
import com.whisperlm.app.ui.navigation.BarHeight
import com.whisperlm.app.ui.screens.workshop.POOR_GREEK
import com.whisperlm.app.ui.theme.Ink
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the screen shows; everything it needs and nothing else, so that it can be drawn without an app around it. */
data class OracleState(
    val exchange: Exchange?,
    val busy: Boolean = false,
    val error: String? = null,
    val engine: LlmState = LlmState.Asleep,
    val chatModel: String? = null,
    val lastStats: LlmStats? = null,
    val memory: Memory? = null,
    /** What the minds are called that think about the next question, and first the one in use. */
    val minds: List<String> = emptyList(),
    /** Who has thought about the last one. */
    val council: Council? = null,
)

class OracleActions(
    val ask: (String) -> Unit = {},
    val again: () -> Unit = {},
    val stop: () -> Unit = {},
    val clear: () -> Unit = {},
    val prepare: () -> Unit = {},
    val dismissError: () -> Unit = {},
    val openDialogue: (Long, Long) -> Unit = { _, _ -> },
    val openWorkshop: () -> Unit = {},
    val record: () -> Unit = {},
)

@Composable
fun OracleScreen(model: OracleModel, openDialogue: (Long, Long) -> Unit, openWorkshop: () -> Unit, record: () -> Unit) {
    val state = OracleState(
        exchange = model.exchange.collectAsStateWithLifecycle().value,
        busy = model.busy.collectAsStateWithLifecycle().value,
        error = model.error.collectAsStateWithLifecycle().value,
        engine = model.engine.collectAsStateWithLifecycle().value,
        chatModel = model.chatModel.collectAsStateWithLifecycle().value,
        lastStats = model.lastStats.collectAsStateWithLifecycle().value,
        memory = model.memory.collectAsStateWithLifecycle().value,
        minds = model.minds.collectAsStateWithLifecycle().value,
        council = model.council.collectAsStateWithLifecycle().value,
    )
    val actions = remember(model) {
        OracleActions(model::ask, model::again, model::stop, model::clear, model::prepare, model::dismissError, openDialogue, openWorkshop, record)
    }
    OracleContent(state, actions)
}

@Composable
fun OracleContent(state: OracleState, actions: OracleActions) {
    val exchange = state.exchange
    val messages = exchange?.messages.orEmpty()
    val brain = LocalBrain.current
    val haptics = LocalHaptics.current
    val wide = LocalFrame.current.wide
    BrainMood(Region.Prefrontal, dim = if (messages.isEmpty()) 0.30f else 0.50f, activity = if (state.busy) 0.9f else 0.12f)
    // Every few words that are said, a cell fires.
    val spoken = exchange?.thinking?.text?.length ?: 0
    LaunchedEffect(spoken / 12) { if (spoken > 0) brain.spark(2) }

    var details by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) list.animateScrollToItem(0) }

    // Nobody should have to touch the screen while waiting for an answer.
    Column(Modifier.fillMaxSize().then(if (state.busy) Modifier.keepScreenOn() else Modifier)) {
        SectionTitle(
            "ΜΝΗΜΗ", engineLine(state), Modifier.statusBarsPadding().padding(start = ScreenEdge - 3.dp, end = 10.dp, top = 12.dp, bottom = 6.dp),
            height = 20.dp, title = Modifier.landingPlace(),
        ) {
            GlyphButton(Glyphs.Info, "Για τον νου", { details = true }, tint = Ink.Soft)
            if (messages.isNotEmpty()) GlyphButton(Glyphs.Trash, "Σβήσιμο της συζήτησης", { forget = true }, tint = Ink.Soft)
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (exchange != null && messages.isEmpty()) {
                Welcome(state, actions)
            } else {
                LazyColumn(
                    Modifier.fillMaxSize().fadingEdges(top = 26.dp, bottom = 14.dp),
                    state = list,
                    reverseLayout = true,
                    contentPadding = PaddingValues(start = ScreenEdge, end = ScreenEdge, top = 28.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Top),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (state.error != null) {
                        item(key = "error") { ErrorCard(state.error, actions, Modifier.animateItem()) }
                    }
                    val thinking = exchange?.thinking
                    if (thinking != null) {
                        item(key = "answer to ${messages.last().id}", contentType = "answer") {
                            Answer(thinking.text, live = true, thinking = thinking, sources = thinking.sources, last = true, busy = true, council = null, actions = actions)
                        }
                    }
                    for (i in messages.indices.reversed()) {
                        val message = messages[i]
                        if (message.role == ChatRole.User) {
                            item(key = message.id, contentType = "question") { Question(message.text, Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)) }
                        } else {
                            // The same key as while it was spoken: it stays where it is and does not start again.
                            val question = messages.getOrNull(i - 1)?.takeIf { it.role == ChatRole.User }?.id
                            item(key = if (question != null) "answer to $question" else message.id, contentType = "answer") {
                                val last = i == messages.lastIndex
                                Answer(message.text, live = false, thinking = null, sources = message.sources, last = last, busy = state.busy, council = state.council.takeIf { last }, actions = actions)
                            }
                        }
                    }
                }
            }
        }

        if (state.chatModel == "" && messages.isNotEmpty()) MindHint(state, actions.openWorkshop, Modifier.padding(horizontal = ScreenEdge).padding(bottom = 8.dp))

        val ime = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
        val below = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + if (wide) 10.dp else BarHeight + 6.dp
        AskBar(
            busy = state.busy, enabled = state.memory != null,
            onAsk = {
                haptics.click()
                brain.spark(4)
                actions.ask(it)
            },
            onStop = {
                haptics.confirm()
                actions.stop()
            },
            onFocus = actions.prepare,
            Modifier.padding(start = ScreenEdge, end = ScreenEdge, top = 4.dp, bottom = maxOf(ime + 10.dp, below)),
        )
    }

    if (details) MindSheet(state, onDismiss = { details = false }, openWorkshop = actions.openWorkshop)
    if (forget) {
        ForgetSheet(
            "Να ξεχαστεί αυτή η συζήτηση;", "Οι συνομιλίες που έχουν ηχογραφηθεί μένουν όπως είναι.", { forget = false }, action = "Σβήσιμο", onForget = actions.clear,
        )
    }
}

/** Who answers here. Of several only one is in the memory at a time, and not always the one that was chosen first: what counts is the choice. */
private fun engineLine(state: OracleState): String {
    val engine = state.engine
    val ready = (engine as? LlmState.Ready)?.model
    val first = state.minds.firstOrNull() ?: ready?.name
    val about = state.minds.size < 2 || engine.who?.name == state.chatModel
    return when {
        state.chatModel == null -> " "
        state.chatModel.isEmpty() -> "Απαντώ με αυτούσια αποσπάσματα"
        engine is LlmState.Waking -> "Ο νους ξυπνά… ${(engine.progress * 100).toInt()}%"
        engine is LlmState.Tuning -> "Μετράω τις δυνάμεις του κινητού…"
        // Of one that only thinks along it is said when somebody asks: the others can do without it.
        engine is LlmState.Failed && about -> "Ο νους δεν ξύπνησε"
        first == null -> "Ρώτα ό,τι έχει ειπωθεί"
        state.minds.size == 2 -> "$first και άλλος ένας"
        state.minds.size > 2 -> "$first και άλλοι ${state.minds.size - 1}"
        ready != null && (state.minds.isEmpty() || ready.file.name == state.chatModel) -> "$first · ${if (ready.onGpu) "κάρτα γραφικών" else "επεξεργαστής"}"
        else -> first
    }
}

@Composable
private fun Welcome(state: OracleState, actions: OracleActions) {
    val memory = state.memory ?: return
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 26.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ThinkingNet(Modifier.size(148.dp, 84.dp), hurry = 0.6f)
        Text(
            when {
                memory.dialogues > 0 -> "Τι θέλεις να θυμηθείς;"
                memory.forming > 1 -> "Οι πρώτες αναμνήσεις σχηματίζονται"
                memory.forming == 1 -> "Η πρώτη ανάμνηση σχηματίζεται"
                else -> "Η μνήμη είναι ακόμα άδεια"
            },
            style = MaterialTheme.typography.headlineSmall, color = Ink.Text, textAlign = TextAlign.Center,
        )
        EpigraphView(if (memory.dialogues == 0) Epigraph.Aristotle else Epigraph.Plato, Modifier.widthIn(max = 420.dp))
        if (memory.dialogues == 0) {
            Text(
                if (memory.forming > 0) "Γράφω όσα ειπώθηκαν. Μόλις τελειώσω, ρώτα με ό,τι θέλεις."
                else "Ηχογράφησε μια συνομιλία ή φέρε ένα αρχείο ήχου. Μετά ρώτα με ό,τι θέλεις για όσα ειπώθηκαν.",
                Modifier.widthIn(max = 420.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Soft, textAlign = TextAlign.Center,
            )
            InkButton(if (memory.forming > 0) "Κι άλλη ανάμνηση" else "Πρώτη ανάμνηση", actions.record, icon = Glyphs.Mic)
        } else {
            FlowRow(
                Modifier.widthIn(max = 520.dp), horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                memory.suggestions.forEachIndexed { i, question ->
                    Arriving(delayMillis = 350 + i * 90) { InkChip(question, icon = Glyphs.Spark) { actions.ask(question) } }
                }
            }
        }
        if (state.chatModel == "" || state.poorGreek) MindHint(state, actions.openWorkshop, Modifier.widthIn(max = 520.dp))
    }
}

/** Pops up a little later than what is around it. */
@Composable
fun Arriving(delayMillis: Int, content: @Composable () -> Unit) {
    val shown = remember { Animatable(0f) }
    val curtain = LocalCurtain.current
    LaunchedEffect(Unit) {
        curtain.awaitOpen()
        delay(delayMillis.toLong())
        shown.animateTo(1f, spring(0.62f, 260f))
    }
    Box(
        Modifier.graphicsLayer {
            alpha = shown.value.coerceIn(0f, 1f)
            scaleX = 0.7f + 0.3f * shown.value
            scaleY = scaleX
        },
    ) { content() }
}

private val OracleState.poorGreek: Boolean get() = (engine as? LlmState.Ready)?.model?.knowsGreek == false

/** The answers could be better with another model, or with any. */
@Composable
private fun MindHint(state: OracleState, openWorkshop: () -> Unit, modifier: Modifier) {
    Glass(modifier.fillMaxWidth(), accent = Ink.Violet) {
        Row(Modifier.touchable(RoundedCornerShape(24.dp), onClick = openWorkshop).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Mind, null, Modifier.size(28.dp), tint = Ink.Violet)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(if (state.poorGreek) POOR_GREEK else "Δώσε μου νου", style = MaterialTheme.typography.titleSmall, color = Ink.Text)
                Text(
                    if (state.poorGreek) "Θα απαντά αργά και με λάθη. Το Gemma τα ξέρει." else "Χωρίς μοντέλο συνομιλίας βρίσκω μόνο τα σημεία που ταιριάζουν.",
                    style = MaterialTheme.typography.bodySmall, color = Ink.Soft,
                )
            }
            Icon(Glyphs.Next, null, Modifier.size(18.dp), tint = Ink.Faint)
        }
    }
}

@Composable
private fun Question(text: String, modifier: Modifier) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, spring(0.68f, 300f)) }
    Box(modifier.fillMaxWidth().widthIn(max = 760.dp), contentAlignment = Alignment.CenterEnd) {
        Glass(
            Modifier.padding(start = 44.dp).graphicsLayer {
                transformOrigin = TransformOrigin(1f, 1f)
                scaleX = 0.7f + 0.3f * shown.value
                scaleY = scaleX
                alpha = shown.value.coerceIn(0f, 1f)
            },
            shape = RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp), color = Color(0xB32A2140), accent = Ink.Gold,
        ) {
            SelectionContainer { Text(text, Modifier.padding(horizontal = 16.dp, vertical = 11.dp), style = MaterialTheme.typography.bodyLarge, color = Ink.Text) }
        }
    }
}

@Composable
private fun Answer(text: String, live: Boolean, thinking: Thinking?, sources: List<Source>, last: Boolean, busy: Boolean, council: Council?, actions: OracleActions) {
    val messages = LocalMessages.current
    val clipboard = LocalClipboard.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().widthIn(max = 760.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (text.isNotBlank()) {
            Glass(Modifier.fillMaxWidth(), shape = RoundedCornerShape(6.dp, 22.dp, 22.dp, 22.dp)) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 13.dp).animateContentSize(spring(0.9f, 500f))) {
                    val styled = remember(text) { richText(text) }
                    if (live) FlowingText(styled, live = true) else SelectionContainer { FlowingText(styled, live = false) }
                }
            }
        }
        // Until the first word, and again between the parts of a long conversation.
        AnimatedVisibility(
            thinking != null && (text.isBlank() || thinking.phase == Thinking.Phase.Reading), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically(),
        ) { if (thinking != null) ThinkingCard(thinking) }

        if (sources.isNotEmpty() && text.isNotBlank()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                sources.distinctBy { it.dialogueId to it.startMs }.take(3).forEach { source ->
                    InkChip("${source.title} · ${Format.time(source.startMs)}", Modifier.widthIn(max = 300.dp), icon = Glyphs.Play, accent = Ink.Teal) {
                        actions.openDialogue(source.dialogueId, source.startMs)
                    }
                }
            }
        }
        if (council != null && text.isNotBlank()) Text(inWords(council), Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall, color = Ink.Soft)
        if (thinking == null && text.isNotBlank()) {
            Row {
                GlyphButton(
                    Glyphs.Copy, "Αντιγραφή",
                    {
                        scope.launch { clipboard.setClipEntry(ClipEntry(android.content.ClipData.newPlainText("Μνήμη", text))) }
                        messages.show("Αντιγράφηκε", Glyphs.Copy)
                    },
                    tint = Ink.Faint, size = 36.dp, glyphSize = 17.dp,
                )
                if (last && !busy) GlyphButton(Glyphs.Again, "Άλλη απάντηση", actions.again, tint = Ink.Faint, size = 36.dp, glyphSize = 17.dp)
            }
        }
    }
}

/** Whoever has chosen several minds sees what has become of the choice. */
private fun inWords(council: Council): String {
    val wrote = council.wrote.joinToString(" και ") { "το $it" }
    return if (council.minds.size < 2) "Απάντησε μόνο $wrote. Σε κουβεντούλα και σε γενικές ερωτήσεις δεν σκέφτονται όλοι." else "Σκέφτηκαν ${council.minds.joinToString(", ")}. Την απάντηση την έγραψε $wrote."
}

/** What is going on before the first word appears, in plain words and with the seconds it takes. */
@Composable
private fun ThinkingCard(thinking: Thinking) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(250)
        }
    }
    val seconds = ((now - thinking.startedAt) / 1000).coerceAtLeast(0)
    Glass(Modifier.fillMaxWidth(), shape = RoundedCornerShape(6.dp, 22.dp, 22.dp, 22.dp), accent = Ink.Gold) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp).animateContentSize(spring(0.9f, 500f)), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            thinking.mind?.let { name ->
                Text(
                    when {
                        thinking.deciding -> "Το $name διαλέγει την πιο σωστή απάντηση"
                        thinking.minds > 1 -> "Νους ${thinking.turn} από τους ${thinking.minds} · $name"
                        else -> "Για αυτό φτάνει ένας: απαντά μόνο το $name"
                    },
                    style = MaterialTheme.typography.labelMedium, color = Ink.PaleGold,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                ThinkingNet(Modifier.size(66.dp, 38.dp), hurry = 1.3f)
                Spacer(Modifier.width(14.dp))
                AnimatedContent(
                    thinking.phase, Modifier.weight(1f),
                    transitionSpec = { (slideInVertically { it / 2 } + fadeIn()) togetherWith (slideOutVertically { -it / 2 } + fadeOut()) }, label = "phase",
                ) { phase ->
                    Column {
                        Text(
                            when (phase) {
                                Thinking.Phase.Searching -> "Ψάχνω στις αναμνήσεις"
                                Thinking.Phase.Waking -> "Ξυπνάω τον νου"
                                Thinking.Phase.Tuning -> "Μετράω τις δυνάμεις του κινητού"
                                Thinking.Phase.Reading -> when {
                                    thinking.parts > 1 -> "Διαβάζω το μέρος ${thinking.part} από τα ${thinking.parts}"
                                    thinking.sources.isEmpty() -> "Σκέφτομαι την ερώτηση"
                                    else -> "Διαβάζω όσα ειπώθηκαν"
                                }
                                Thinking.Phase.Speaking -> "Βρίσκω τα λόγια"
                            },
                            style = MaterialTheme.typography.titleSmall, color = Ink.Text,
                        )
                        Text(
                            when (phase) {
                                Thinking.Phase.Waking -> "Φορτώνω το μοντέλο στη μνήμη"
                                Thinking.Phase.Tuning -> "Γίνεται μόνο μία φορά για κάθε μοντέλο"
                                Thinking.Phase.Reading -> thinking.sources.map { it.title }.distinct().let { titles ->
                                    when (titles.size) {
                                        0 -> "Χωρίς να ανοίξω κάποια συνομιλία"
                                        1 -> "«${titles[0]}»"
                                        else -> "«${titles[0]}» και ${if (titles.size == 2) "άλλη μία" else "άλλες ${titles.size - 1}"}"
                                    }
                                }
                                else -> "Μια στιγμή…"
                            },
                            style = MaterialTheme.typography.bodySmall, color = Ink.Soft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text("$seconds″", Modifier.semantics { contentDescription = "$seconds δευτερόλεπτα" }, style = MaterialTheme.typography.labelMedium, color = Ink.Faint)
            }
            AxonProgress(thinking.fraction, thickness = 4.dp)
            // What each of them has said, until one of the answers is chosen.
            for (draft in thinking.drafts) {
                Column(Modifier.padding(top = 2.dp)) {
                    Text("${draft.mind}:", style = MaterialTheme.typography.labelSmall, color = Ink.Faint)
                    Text(draft.text, style = MaterialTheme.typography.bodySmall, color = Ink.Soft, maxLines = 8, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ErrorCard(text: String, actions: OracleActions, modifier: Modifier) {
    Glass(modifier.fillMaxWidth().widthIn(max = 760.dp), accent = Ink.Coral) {
        Row(Modifier.padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Warning, null, Modifier.size(22.dp), tint = Ink.Coral)
            Text(text, Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
            GlyphButton(Glyphs.Again, "Ξανά", actions.again, tint = Ink.Text)
            GlyphButton(Glyphs.Close, "Κλείσιμο", actions.dismissError, tint = Ink.Faint)
        }
    }
}

@Composable
private fun AskBar(busy: Boolean, enabled: Boolean, onAsk: (String) -> Unit, onStop: () -> Unit, onFocus: () -> Unit, modifier: Modifier) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val ready = text.isNotBlank() && enabled
    val strength by animateFloatAsState(if (ready || busy) 1f else 0f, label = "send")
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        InkField(
            text, { text = it }, "Ρώτα τη Μνημοσύνη…", Modifier.weight(1f).onFocusChanged { if (it.hasFocus) onFocus() }, singleLine = false, maxLines = 5,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
        Box(
            Modifier
                .size(50.dp)
                .drawWithContent {
                    halo(center, size.minDimension * 0.95f, Ink.Gold.copy(alpha = 0.40f * strength))
                    drawContent()
                }
                .touchable(CircleShape, enabled = busy || ready) {
                    if (busy) {
                        onStop()
                    } else {
                        onAsk(text)
                        text = ""
                        focus.clearFocus()
                    }
                }
                .background(Ink.Panel)
                .background(Brush.verticalGradient(listOf(Ink.Gold.copy(alpha = 0.10f + 0.34f * strength), Ink.Gold.copy(alpha = 0.04f + 0.14f * strength))))
                .border(1.2.dp, Ink.Gold.copy(alpha = 0.22f + 0.68f * strength), CircleShape)
                .clip(CircleShape)
                .semantics { contentDescription = if (busy) "Σταμάτα" else "Ρώτα" },
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(busy, transitionSpec = { (scaleIn() + fadeIn()) togetherWith (scaleOut() + fadeOut()) }, label = "send or stop") { stop ->
                Icon(if (stop) Glyphs.Stop else Glyphs.Send, null, Modifier.size(23.dp), tint = Ink.PaleGold.copy(alpha = 0.45f + 0.55f * strength))
            }
        }
    }
}

/** For those who want to know what is thinking there, and how fast. */
@Composable
private fun MindSheet(state: OracleState, onDismiss: () -> Unit, openWorkshop: () -> Unit) {
    InkSheet(onDismiss) { close ->
        SheetTitle("Νοῦς", "Όλα γίνονται μέσα στο κινητό. Τίποτα δεν φεύγει από εδώ.")
        val model = (state.engine as? LlmState.Ready)?.model
        if (state.minds.size > 1) {
            Fact("Σε χρήση", state.minds.first())
            Fact("Σκέφτονται μαζί", state.minds.drop(1).joinToString(", "))
        }
        if (model != null) {
            Fact(if (state.minds.size > 1) "Στη μνήμη τώρα" else "Μοντέλο", model.name)
            Fact("Τύπος", model.description)
            Fact("Τρέχει σε", if (model.onGpu) "Κάρτα γραφικών (${model.device})" else "Επεξεργαστή, ${Format.count(model.threads, "πυρήνας", "πυρήνες")}")
            Fact("Μνήμη συζήτησης", "${Format.number(model.contextSize.toLong())} σύμβολα")
            if (model.light) Fact("Μνήμη κινητού", "Είναι μεγάλο για αυτό το κινητό. Διαβάζεται μέσα από το αρχείο του, και αργεί περισσότερο.")
            model.tuning?.let {
                Fact("Ταχύτητα ανάγνωσης", speed(if (model.onGpu) it.gpuPromptSpeed else it.promptSpeed))
                Fact("Ταχύτητα γραφής", speed(if (model.onGpu) it.gpuOutputSpeed else it.outputSpeed))
            }
        } else {
            Text(
                when {
                    state.chatModel.isNullOrEmpty() -> "Δεν υπάρχει ακόμα μοντέλο συνομιλίας."
                    state.engine is LlmState.Failed -> (state.engine as LlmState.Failed).reason
                    else -> "«${state.chatModel}» κοιμάται. Ξυπνά μόλις το ρωτήσεις κάτι."
                },
                style = MaterialTheme.typography.bodyMedium, color = Ink.Text,
            )
        }
        state.lastStats?.let { stats ->
            Spacer(Modifier.height(2.dp))
            Text("Η τελευταία απάντηση", style = MaterialTheme.typography.titleSmall, color = Ink.PaleGold)
            Fact("Διάβασε", "${stats.promptTokens - stats.reusedTokens} σύμβολα σε ${seconds(stats.promptMs)}" + if (stats.reusedTokens > 0) " (θυμόταν ${stats.reusedTokens})" else "")
            Fact("Έγραψε", "${stats.outputTokens} σύμβολα σε ${seconds(stats.outputMs)} · ${speed(stats.tokensPerSecond)}")
        }
        InkButton("Εργαστήριον", { close(openWorkshop) }, Modifier.fillMaxWidth(), icon = Glyphs.Workshop, style = ButtonStyle.Quiet)
    }
}

private fun speed(perSecond: Float) = String.format(Locale.forLanguageTag("el"), "%.1f σύμβολα/δευτ.", perSecond)
private fun seconds(ms: Long) = String.format(Locale.forLanguageTag("el"), "%.1f δευτ.", ms / 1000f)

@Composable
fun Fact(name: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(name, Modifier.width(132.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.Faint)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
    }
}

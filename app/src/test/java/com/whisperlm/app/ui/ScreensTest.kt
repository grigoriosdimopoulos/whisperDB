package com.whisperlm.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.audio.PlaybackState
import com.whisperlm.app.core.settings.Settings
import com.whisperlm.app.data.ProcessedLine
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Heard
import com.whisperlm.app.memory.Found
import com.whisperlm.app.memory.Search
import com.whisperlm.app.memory.Thinking
import com.whisperlm.app.ml.llm.LlmState
import com.whisperlm.app.ml.llm.LoadedModel
import com.whisperlm.app.ml.llm.Tuning
import com.whisperlm.app.ml.models.Ear
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelImport
import com.whisperlm.app.ml.models.ModelKind
import com.whisperlm.app.processing.LearningState
import com.whisperlm.app.processing.Progress
import com.whisperlm.app.processing.RecordingState
import com.whisperlm.app.processing.Stage
import com.whisperlm.app.ui.navigation.AxonBar
import com.whisperlm.app.ui.navigation.BarSignals
import com.whisperlm.app.ui.navigation.Tab
import com.whisperlm.app.ui.screens.dialogue.DialogueActions
import com.whisperlm.app.ui.screens.dialogue.DialogueContent
import com.whisperlm.app.ui.screens.dialogue.DialogueView
import com.whisperlm.app.ui.screens.dialogues.DialoguesActions
import com.whisperlm.app.ui.screens.dialogues.DialoguesContent
import com.whisperlm.app.ui.screens.hearing.Forming
import com.whisperlm.app.ui.screens.hearing.HearingActions
import com.whisperlm.app.ui.screens.hearing.HearingContent
import com.whisperlm.app.ui.screens.initiation.Allowed
import com.whisperlm.app.ui.screens.initiation.InitiationActions
import com.whisperlm.app.ui.screens.initiation.InitiationContent
import com.whisperlm.app.ui.screens.oracle.Exchange
import com.whisperlm.app.ui.screens.oracle.Memory
import com.whisperlm.app.ui.screens.oracle.OracleActions
import com.whisperlm.app.ui.screens.oracle.OracleContent
import com.whisperlm.app.ui.screens.oracle.OracleState
import com.whisperlm.app.ui.screens.people.Bond
import com.whisperlm.app.ui.screens.people.Circle
import com.whisperlm.app.ui.screens.people.PeopleActions
import com.whisperlm.app.ui.screens.people.PeopleContent
import com.whisperlm.app.ui.screens.person.PersonActions
import com.whisperlm.app.ui.screens.person.PersonContent
import com.whisperlm.app.ui.screens.self.LicencesScreen
import com.whisperlm.app.ui.screens.self.SelfActions
import com.whisperlm.app.ui.screens.self.SelfContent
import com.whisperlm.app.ui.screens.self.Statistics
import com.whisperlm.app.ui.screens.workshop.ModelActions
import com.whisperlm.app.ui.screens.workshop.Room
import com.whisperlm.app.ui.screens.workshop.WorkshopActions
import com.whisperlm.app.ui.screens.workshop.WorkshopContent
import com.whisperlm.app.ui.screens.workshop.WorkshopState
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every screen with something in it, on the narrow display of a folding phone and on the wide one. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w369dp-h905dp-420dpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val tuning = Tuning(720_425_024, 4, 6, 118f, 17.4f, Tuning.GpuResult.Works, "Adreno (TM) 750", 260f, 24f)
    private val loaded = LoadedModel(File("gemma-3-1b-it-qat-Q4_0.gguf"), "Gemma 3 1B", "gemma3 1B Q4_0", 4096, false, "NEON DOTPROD I8MM", 4, tuning)
    private val answered = OracleState(Exchange(Sample.chat, null), engine = LlmState.Ready(loaded), chatModel = "gemma", memory = Memory(4, emptyList()))

    private fun shot(name: String, tab: Tab? = null, wide: Boolean = false, background: String = "b1", dim: Float = 0.45f, wait: Long = 4_500, content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Shots.Stage(background, dim) {
                CompositionLocalProvider(LocalFrame provides Frame(wide)) {
                    Row(Modifier.fillMaxSize()) {
                        if (wide) AxonBar(tab ?: Tab.Self, {}, BarSignals(), vertical = true)
                        Box(Modifier.weight(1f)) {
                            content()
                            if (tab != null && !wide) AxonBar(tab, {}, BarSignals(), Modifier.align(Alignment.BottomCenter))
                        }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(wait)
        Shots.take(rule, name)
    }

    @Test fun oracleEmpty() = shot("oracle-empty", Tab.Oracle) { OracleContent(OracleState(Exchange(emptyList(), null), chatModel = "", memory = Memory(0, emptyList())), OracleActions()) }

    @Test fun oracleForming() = shot("oracle-forming", Tab.Oracle) {
        OracleContent(OracleState(Exchange(emptyList(), null), chatModel = "gemma", memory = Memory(0, emptyList(), forming = 2)), OracleActions())
    }

    @Test fun oracleWelcome() = shot("oracle-welcome", Tab.Oracle) {
        OracleContent(
            answered.copy(exchange = Exchange(emptyList(), null), memory = Memory(4, listOf("Τι είπαμε σήμερα;", "Τι είπαμε χθες;", "Γιώργος: τι είπε τελευταία;", "Τι συμφωνήσαμε να κάνουμε;", "Ποια ραντεβού αναφέραμε;"))),
            OracleActions(),
        )
    }

    @Test fun oraclePoorGreek() = shot("oracle-poor-greek", Tab.Oracle) {
        val tiny = loaded.copy(name = "TinyLlama 1.1B Chat", piecesPerGreekLetter = 1.27f)
        OracleContent(answered.copy(exchange = Exchange(emptyList(), null), engine = LlmState.Ready(tiny), memory = Memory(4, listOf("Τι είπαμε σήμερα;"))), OracleActions())
    }

    @Test fun oracleThinking() = shot("oracle-thinking", Tab.Oracle) {
        OracleContent(answered.copy(exchange = Exchange(Sample.chat, Thinking(Thinking.Phase.Reading, 0.6f, Sample.chat[1].sources)), busy = true), OracleActions())
    }

    @Test fun oracleSpeaking() = shot("oracle-speaking", Tab.Oracle) {
        OracleContent(answered.copy(exchange = Exchange(Sample.chat, Thinking(Thinking.Phase.Speaking, null, Sample.chat[1].sources, "Δεν τρώει γαλακτοκομικά, γι' αυτό η Ελένη")), busy = true), OracleActions())
    }

    @Test fun hearingRest() = shot("hearing-rest", Tab.Hearing) {
        HearingContent(RecordingState.Idle, null, listOf(Forming(Sample.dialogues[1], Progress(Stage.Words, 0.45f, voices = 2))), Ear.Sharp, HearingActions())
    }

    @Test fun hearingFirst() = shot("hearing-first", Tab.Hearing) { HearingContent(RecordingState.Idle, null, emptyList(), Ear.None, HearingActions()) }

    @Test fun hearingDull() = shot("hearing-dull", Tab.Hearing) { HearingContent(RecordingState.Idle, null, emptyList(), Ear.Dull, HearingActions()) }

    @Test fun hearingActive() = shot("hearing-active", Tab.Hearing) { HearingContent(RecordingState.Active(754_000, 0.7f, false), null, emptyList(), Ear.Sharp, HearingActions()) }

    @Test fun hearingPaused() = shot("hearing-paused", Tab.Hearing) { HearingContent(RecordingState.Active(754_000, 0f, paused = true), null, emptyList(), Ear.Sharp, HearingActions()) }

    @Test fun hearingCutOff() = shot("hearing-cut-off", Tab.Hearing) {
        HearingContent(RecordingState.Active(754_000, 0f, paused = false, cutOff = true), null, emptyList(), Ear.Sharp, HearingActions())
    }

    @Test fun dialogues() = shot("dialogues", Tab.Dialogues) {
        DialoguesContent(Sample.dialogues.map { Found(it) }, Sample.dialogues, "", mapOf(12L to Progress(Stage.Words, 0.45f)), emptySet(), null, DialoguesActions())
    }

    @Test fun dialoguesSearch() = shot("dialogues-search", Tab.Dialogues) {
        DialoguesContent(Search(Sample.memory).find("παστίτσιο", Sample.dialogues), Sample.dialogues, "παστίτσιο", emptyMap(), emptySet(), null, DialoguesActions())
    }

    @Test fun dialoguesEmpty() = shot("dialogues-empty", Tab.Dialogues) { DialoguesContent(emptyList(), emptyList(), "", emptyMap(), emptySet(), null, DialoguesActions()) }

    @Test fun dialogue() = shot("dialogue", dim = 0.6f) {
        DialogueContent(
            DialogueView(Sample.dialogues[0], Sample.lines, known = Sample.people), mutableStateOf(PlaybackState(File("a"), true, 22_500, 1_504_000)), -1, DialogueActions(),
        )
    }

    /** It has a text, and is being listened to with a better model. */
    @Test fun dialogueAgain() = shot("dialogue-again", dim = 0.6f) {
        val lines = Sample.lines.take(2).map { ProcessedLine(it.speaker, it.startMs, it.endMs, it.text) }
        DialogueContent(
            DialogueView(Sample.dialogues[0].copy(state = DialogueState.Again), Sample.lines, Progress(Stage.Words, 0.35f, lines, 3), known = Sample.people),
            mutableStateOf(PlaybackState(File("a"), false, 0, 1_504_000)), null, DialogueActions(),
        )
    }

    @Test fun dialogueForming() = shot("dialogue-forming", dim = 0.6f) {
        val lines = Sample.lines.take(3).map { ProcessedLine(it.speaker, it.startMs, it.endMs, it.text) }
        DialogueContent(
            DialogueView(Sample.dialogues[1], progress = Progress(Stage.Words, 0.35f, lines, 3)), mutableStateOf(PlaybackState(File("a"), false, 0, 372_000)), null, DialogueActions(),
        )
    }

    /** All of it was listened to, and not a word came out: the app says what it did, and offers to try again. */
    @Test fun dialogueWordless() = shot("dialogue-wordless", dim = 0.6f) {
        val heard = Heard(776_000, 776_000, 2_800, 0, 23, 23, 0, -39, 0, clear = false, twice = false)
        DialogueContent(
            DialogueView(Sample.dialogues[1].copy(title = "Στο συνεργείο", durationMs = 776_000, state = DialogueState.Ready, ear = "cohere-transcribe-2b.gguf", heard = heard)),
            mutableStateOf(PlaybackState(File("a"), false, 0, 776_000)), -1, DialogueActions(),
        )
    }

    /** Words came out of a noise as loud as the voices: the app says that they are worth less. */
    @Test fun dialogueNoisy() = shot("dialogue-noisy", dim = 0.6f) {
        val heard = Heard(1_504_000, 1_504_000, 1_390_000, 0, 44, 2, 2_610, -39, -36, clear = false, twice = false, noisy = true)
        DialogueContent(
            DialogueView(Sample.dialogues[0].copy(heard = heard), Sample.lines, known = Sample.people), mutableStateOf(PlaybackState(File("a"), false, 0, 1_504_000)), -1, DialogueActions(),
        )
    }

    /** An older version called it silent. It is listened to again, and there is no old text to speak of. */
    @Test fun dialogueWordlessAgain() = shot("dialogue-wordless-again", dim = 0.6f) {
        val lines = Sample.lines.take(2).map { ProcessedLine(it.speaker, it.startMs, it.endMs, it.text) }
        DialogueContent(
            DialogueView(Sample.dialogues[1].copy(title = "Στο συνεργείο", durationMs = 776_000, state = DialogueState.Again), progress = Progress(Stage.Words, 0.2f, lines, 2)),
            mutableStateOf(PlaybackState(File("a"), false, 0, 776_000)), null, DialogueActions(),
        )
    }

    /** With an older model, in a noise as loud as the voices: nothing was given to it, and the app says why. */
    @Test fun dialogueWordlessWhisper() = shot("dialogue-wordless-whisper", dim = 0.6f) {
        val heard = Heard(776_000, 0, 700_000, 0, 0, 0, 0, -39, -36, clear = false, twice = false, noisy = true)
        DialogueContent(
            DialogueView(Sample.dialogues[1].copy(title = "Στο συνεργείο", durationMs = 776_000, state = DialogueState.Ready, ear = "ggml-large-v3-turbo-q5_0.bin", heard = heard)),
            mutableStateOf(PlaybackState(File("a"), false, 0, 776_000)), -1, DialogueActions(),
        )
    }

    /** Not a word at first, so every second of it is listened to once more. */
    @Test fun dialogueFormingAgain() = shot("dialogue-forming-again", dim = 0.6f) {
        DialogueContent(
            DialogueView(Sample.dialogues[1], progress = Progress(Stage.Words, 0.35f, emptyList(), 2, again = true)), mutableStateOf(PlaybackState(File("a"), false, 0, 372_000)), null, DialogueActions(),
        )
    }

    @Test fun dialogueFailed() = shot("dialogue-failed", dim = 0.6f) {
        DialogueContent(
            DialogueView(Sample.dialogues[1].copy(state = DialogueState.Failed), error = "Το μοντέλο ακοής δεν διαβάζεται. Ίσως δεν κατέβηκε ολόκληρο."),
            mutableStateOf(PlaybackState(File("a"), false, 0, 372_000)), null, DialogueActions(),
        )
    }

    private val circle = Circle(Sample.people, listOf(Bond(1, 2, 4), Bond(1, 3, 3), Bond(1, 4, 1), Bond(1, 5, 2), Bond(1, 6, 2), Bond(2, 6, 2)), 1)

    @Test fun people() = shot("people", Tab.People) { PeopleContent(circle, PeopleActions()) }
    @Test fun peopleEmpty() = shot("people-empty", Tab.People) { PeopleContent(Circle(emptyList(), emptyList(), 2), PeopleActions()) }
    @Test fun person() = shot("person") { PersonContent(Sample.people[1], Sample.dialogues.take(1), LearningState.Idle, PersonActions()) }

    private val statistics = Statistics.of(Sample.dialogues, Sample.memory, Sample.people)

    @Test fun self() = shot("self", Tab.Self) { SelfContent(Sample.people[0], statistics, Settings(language = "el"), Sample.models, LearningState.Idle, SelfActions()) }
    @Test fun licences() = shot("licences") { LicencesScreen {} }

    private val workshop = WorkshopState(
        Sample.models, null, Settings(language = "el"), LlmState.Ready(loaded), false, tuning, "NEON DOTPROD I8MM", Room(1_200_000_000, 3_900_000_000, 88_000_000_000),
    )

    @Test fun workshop() = shot("workshop") { WorkshopContent(workshop, ModelActions(), WorkshopActions()) }

    @Test fun workshopEmpty() = shot("workshop-empty") {
        WorkshopContent(WorkshopState(emptyList(), ModelImport(0.42f), Settings(language = "")), ModelActions(), WorkshopActions())
    }

    private val whisper = Sample.models.map { if (it.kind == ModelKind.Speech) ModelFile(it.kind, Sample.sized("ggml-large-v3-turbo-q5_0.bin", 574_041_195), true) else it }

    @Test fun workshopDull() = shot("workshop-dull") { WorkshopContent(workshop.copy(models = whisper), ModelActions(), WorkshopActions()) }

    @Test fun workshopRehearing() = shot("workshop-rehearing") { WorkshopContent(workshop.copy(importing = ModelImport(1f, arrived = true), dull = 14), ModelActions(), WorkshopActions()) }

    @Test fun workshopHearingAgain() = shot("workshop-hearing-again") { WorkshopContent(workshop.copy(again = 9), ModelActions(), WorkshopActions()) }

    @Test fun workshopPoorGreek() = shot("workshop-poor-greek") {
        WorkshopContent(workshop.copy(engine = LlmState.Ready(loaded.copy(piecesPerGreekLetter = 1.27f))), ModelActions(), WorkshopActions())
    }

    @Test fun workshopListening() = shot("workshop-listening") { WorkshopContent(workshop.copy(listening = true), ModelActions(), WorkshopActions()) }

    @Test fun workshopTesting() = shot("workshop-testing") { WorkshopContent(workshop.copy(testingGpu = true), ModelActions(), WorkshopActions()) }

    private fun initiation(step: Int) = shot("initiation-$step", dim = if (step == 0) 0.15f else 0.45f) {
        InitiationContent(step, {}, null, WorkshopState(emptyList()), ModelActions(), Allowed(true, false), InitiationActions())
    }

    @Test fun initiation0() = initiation(0)
    @Test fun initiation1() = initiation(1)
    @Test fun initiation2() = initiation(2)
    @Test fun initiation3() = initiation(3)

    @Test @Config(qualifiers = "w700dp-h823dp-420dpi") fun wideDialogues() = shot("wide-dialogues", Tab.Dialogues, true, dim = 0.55f) {
        Row {
            Box(Modifier.weight(0.45f)) { DialoguesContent(Sample.dialogues.map { Found(it) }, Sample.dialogues, "", emptyMap(), emptySet(), 11, DialoguesActions()) }
            Box(Modifier.weight(0.55f)) {
                DialogueContent(
                    DialogueView(Sample.dialogues[0], Sample.lines), mutableStateOf(PlaybackState(File("a"), true, 22_500, 1_504_000)), -1, DialogueActions(back = null),
                )
            }
        }
    }

    @Test @Config(qualifiers = "w700dp-h823dp-420dpi") fun wideOracle() = shot("wide-oracle", Tab.Oracle, true) { OracleContent(answered, OracleActions()) }
    @Test @Config(qualifiers = "w700dp-h823dp-420dpi") fun widePeople() = shot("wide-people", Tab.People, true) { PeopleContent(circle, PeopleActions()) }
    @Test @Config(qualifiers = "w360dp-h700dp-420dpi") fun shortHearing() = shot("short-hearing", Tab.Hearing) {
        HearingContent(RecordingState.Active(754_000, 0.7f, false), null, emptyList(), Ear.Sharp, HearingActions())
    }

    @Test @Config(qualifiers = "w360dp-h700dp-420dpi") fun shortHearingRest() = shot("short-hearing-rest", Tab.Hearing) {
        HearingContent(RecordingState.Idle, null, listOf(Forming(Sample.dialogues[1], Progress(Stage.Words, 0.45f, voices = 2))), Ear.Sharp, HearingActions())
    }

    @Test @Config(qualifiers = "w700dp-h823dp-420dpi") fun wideHearing() = shot("wide-hearing", Tab.Hearing, true) {
        HearingContent(RecordingState.Active(754_000, 0.7f, false), null, emptyList(), Ear.Sharp, HearingActions())
    }
    @Test @Config(qualifiers = "w700dp-h823dp-420dpi") fun wideWorkshop() = shot("wide-workshop", null, true) { WorkshopContent(workshop, ModelActions(), WorkshopActions()) }
}

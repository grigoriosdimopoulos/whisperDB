package com.whisperlm.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperlm.app.core.audio.PlaybackState
import com.whisperlm.app.core.settings.EarNote
import com.whisperlm.app.core.settings.Settings
import com.whisperlm.app.data.ProcessedLine
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Heard
import com.whisperlm.app.domain.Line
import com.whisperlm.app.domain.Trial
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
import com.whisperlm.app.ml.models.Recommended
import com.whisperlm.app.processing.LearningState
import com.whisperlm.app.processing.Progress
import com.whisperlm.app.processing.RecordingState
import com.whisperlm.app.processing.Stage
import com.whisperlm.app.processing.Trying
import com.whisperlm.app.ui.components.LocalMessages
import com.whisperlm.app.ui.components.Messages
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
import org.junit.Assert.assertEquals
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

    /** @param then what the screen has to say, asked of it once it stands still */
    private fun shot(
        name: String, tab: Tab? = null, wide: Boolean = false, background: String = "b1", dim: Float = 0.45f, wait: Long = 4_500, then: () -> Unit = {}, content: @Composable () -> Unit,
    ) {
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
        then()
    }

    private fun says(text: String, times: Int = 1) = rule.onAllNodesWithText(text, substring = true).assertCountEquals(times)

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

    @Test fun oracleParts() = shot("oracle-parts", Tab.Oracle, then = { says("Διαβάζω το μέρος 2 από τα 3") }) {
        val first = "**0:00 – 5:10**\n- Η ομάδα τελειώνει την παρουσίαση ως την Παρασκευή.\n- Ο Νίκος φέρνει τους αριθμούς των πωλήσεων."
        val asked = listOf(Sample.chat[0].copy(text = "Κάνε μου σύνοψη της τελευταίας συνομιλίας"))
        OracleContent(answered.copy(exchange = Exchange(asked, Thinking(Thinking.Phase.Reading, 0.4f, Sample.chat[1].sources, first, part = 2, parts = 3)), busy = true), OracleActions())
    }

    /** Two have answered, and the one in use reads what they say. */
    @Test fun oracleTogether() = shot(
        "oracle-together", Tab.Oracle,
        then = {
            says("Το Gemma 4 · E4B διαλέγει την πιο σωστή απάντηση")
            says("Nemotron 3.5 Bolt · E4B:")
            says("Η Ελένη, γιατί δεν τρώει γαλακτοκομικά.")
            says("Το κατσικίσιο γάλα το πίνει η Ελένη.")
            says("Το κατσικίσιο γάλα είναι για την Ελένη.")
        },
    ) {
        val drafts = listOf(Thinking.Draft("Nemotron 3.5 Bolt · E4B", "Η Ελένη, γιατί δεν τρώει γαλακτοκομικά."), Thinking.Draft("Qwen 3.5 · 9B", "Το κατσικίσιο γάλα το πίνει η Ελένη."), Thinking.Draft("Gemma 4 · E4B", "Το κατσικίσιο γάλα είναι για την Ελένη."))
        OracleContent(answered.copy(exchange = Exchange(Sample.chat.take(1), Thinking(Thinking.Phase.Reading, 0.5f, Sample.chat[1].sources, mind = "Gemma 4 · E4B", turn = 3, minds = 3, drafts = drafts, deciding = true)), busy = true), OracleActions())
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

    /** Somebody talks over somebody else's words: the lines of both are being spoken. */
    @Test fun dialogueTogether() = shot("dialogue-together", dim = 0.6f) {
        val lines = Sample.lines + listOf(Line(120, 2, 22_000, 25_000, "Το ξέρω, βρε παιδί μου."), Line(121, 1, 24_300, 25_800, "Κι εγώ της το είπα!"))
        DialogueContent(
            DialogueView(Sample.dialogues[0], lines.sortedBy { it.startMs }, known = Sample.people), mutableStateOf(PlaybackState(File("a"), true, 23_400, 1_504_000)), -1, DialogueActions(),
        )
    }

    /** The voices are known and are being pulled apart. */
    @Test fun dialogueApart() = shot("dialogue-apart", dim = 0.6f, then = { says("Άκουσα 3 φωνές. Τις χωρίζω όπου μιλάνε μαζί. Μπορείς να φύγεις από εδώ, συνεχίζω.") }) {
        DialogueContent(DialogueView(Sample.dialogues[1], progress = Progress(Stage.Voices, 0.6f, voices = 3)), mutableStateOf(PlaybackState(File("a"), false, 0, 372_000)), null, DialogueActions())
    }

    /** Since the app takes the time: who wrote it and how long that took, and in the menu who would listen now. */
    @Test fun dialogueTimed() = shot(
        "dialogue-timed", dim = 0.6f,
        then = {
            says("Γράφτηκε με το Cohere Transcribe 2 Nano σε 3:13 · οι φωνές ξεχωρίστηκαν σε 0:41")
            rule.onAllNodesWithContentDescription("Περισσότερα").onFirst().performClick()
            rule.mainClock.advanceTimeBy(1_500)
            says("Με το Cohere Transcribe 2, που είναι τώρα σε χρήση")
            // Nothing begins before it is said what becomes of the old text.
            rule.onNodeWithText("Άκουσέ την ξανά").performSemanticsAction(SemanticsActions.OnClick)
            rule.mainClock.advanceTimeBy(3_000)
            says("Θα την ακούσει το Cohere Transcribe 2. Οι διορθώσεις που έκανες στο κείμενο θα αντικατασταθούν.")
        },
    ) {
        val heard = Heard(1_504_000, 1_480_000, 1_390_000, 0, 44, 2, 2_610, -52, -31, clear = true, twice = false, voicesMs = 41_000, wordsMs = 193_000, along = 1, judged = true, settled = 4)
        DialogueContent(
            DialogueView(Sample.dialogues[0].copy(ear = "cohere-transcribe-2.0-nano-Q4_K_M.gguf", heard = heard), Sample.lines, known = Sample.people, hearsWith = listOf("Cohere Transcribe 2")),
            mutableStateOf(PlaybackState(File("a"), false, 0, 1_504_000)), -1, DialogueActions(),
        )
    }

    /** The model in use wrote nothing, so another one did. */
    @Test fun dialogueStandIn() = shot(
        "dialogue-stand-in", dim = 0.6f,
        then = {
            says("Γράφτηκε με το Cohere Transcribe 2 Nano σε 3:13")
            says("Πρώτα την άκουσε το Cohere Transcribe 2 και δεν έγραψε ούτε λέξη")
        },
    ) {
        val heard = Heard(1_504_000, 1_480_000, 1_390_000, 0, 44, 2, 2_610, -52, -31, clear = true, twice = false, wordsMs = 193_000, inVain = Recommended.LARGE)
        DialogueContent(
            DialogueView(Sample.dialogues[0].copy(ear = "cohere-transcribe-2.0-nano-Q4_K_M.gguf", heard = heard), Sample.lines, known = Sample.people),
            mutableStateOf(PlaybackState(File("a"), false, 0, 1_504_000)), -1, DialogueActions(),
        )
    }

    /** Not a word came out: the app finds out whether the model works, and then lets another one listen. */
    @Test fun dialogueTrying() {
        val first = Progress(Stage.Words, 1f, voices = 2, ear = "Cohere Transcribe 2", trying = true)
        var progress by mutableStateOf(first)
        shot(
            "dialogue-trying", dim = 0.6f,
            then = {
                says("Δοκιμάζω το μοντέλο ακοής…")
                says("Το Cohere Transcribe 2 δεν έγραψε ούτε λέξη. Του δίνω τρεις έτοιμες προτάσεις, να δω αν δουλεύει σε αυτό το κινητό.")
                // One that has written nothing on this phone yet is tried before it is given the recording.
                progress = Progress(Stage.Words, voices = 2, ear = "Cohere Transcribe 2", trying = true, untried = true)
                rule.mainClock.advanceTimeBy(1_500)
                says("Δοκιμάζω το μοντέλο ακοής…")
                says("Το Cohere Transcribe 2 δεν έχει δείξει ακόμα ότι δουλεύει σε αυτό το κινητό. Του δίνω πρώτα τρεις έτοιμες προτάσεις, μισό λεπτό δουλειά.")
                progress = Progress(Stage.Words, 0.35f, voices = 2, after = "Cohere Transcribe 2", ear = "Cohere Transcribe 2 Nano")
                rule.mainClock.advanceTimeBy(1_500)
                says("Το Cohere Transcribe 2 δεν έγραψε τίποτα. Τώρα την ακούει το Cohere Transcribe 2 Nano.")
                says("Γράφω όσα ειπώθηκαν… 35%")
                // One that was not asked at all, because it does not work here, is not said to have written nothing.
                progress = Progress(Stage.Words, 0.35f, voices = 2, instead = "Cohere Transcribe 2", ear = "Cohere Transcribe 2 Nano")
                rule.mainClock.advanceTimeBy(1_500)
                says("Το Cohere Transcribe 2 δεν πέρασε τη δοκιμή σε αυτό το κινητό. Τη συνομιλία την ακούει το Cohere Transcribe 2 Nano.")
                says("δεν έγραψε τίποτα", times = 0)
            },
        ) {
            DialogueContent(DialogueView(Sample.dialogues[1], progress = progress), mutableStateOf(PlaybackState(File("a"), false, 0, 372_000)), null, DialogueActions())
        }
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

    /** All of it was listened to, and not a word came out: the app says what it did and with which model, and offers to try again. */
    @Test fun dialogueWordless() = shot(
        "dialogue-wordless", dim = 0.6f,
        then = {
            says("στάθμη -39 dB · χρόνος ακρόασης 3:24")
            says("Την άκουσε το Cohere Transcribe 2")
            says("3:24")
        },
    ) {
        val heard = Heard(776_000, 776_000, 2_800, 0, 23, 23, 0, -39, 0, clear = false, twice = false)
        DialogueContent(
            DialogueView(Sample.dialogues[1].copy(title = "Στο συνεργείο", durationMs = 776_000, state = DialogueState.Ready, ear = "cohere-transcribe-2.0-Q4_K_M.gguf", heard = heard.copy(voicesMs = 52_000, wordsMs = 204_000))),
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

    /** The small model is in use, under the name a browser gave it the second time: the large one is offered with what was measured of both. */
    @Test fun workshopSmall() = shot(
        "workshop-small",
        then = {
            says("Cohere Transcribe 2 · 1,4\u00A0GB")
            says("5 λάθη στις 100 λέξεις")
            // What is on the phone is known under its numbered name, says what was measured of it, and is not offered once more.
            says("Cohere Transcribe 2 Nano · 335", times = 0)
            says("10 λάθη στις 100 λέξεις")
            says("Εδώ θέλει 9\u00A0δευτερόλεπτα για κάθε λεπτό που ακούει")
            says("Στη δοκιμή έγραψε σωστά 36 από τις 39 λέξεις")
            says("Δοκιμή ξανά")
            // The way a trial goes is told once, and not under the minds as well.
            says("Στη δοκιμή ένα μοντέλο ακούει τρεις ελληνικές προτάσεις")
            says("σαν από τρία μέτρα μακριά")
            says("Κι άλλα για δοκιμή")
        },
    ) {
        val nano = Sample.models.map { if (it.kind == ModelKind.Speech) ModelFile(it.kind, Sample.sized("cohere-transcribe-2.0-nano-Q4_K_M _1_.gguf", 334_728_224), true, sharp = true) else it }
        WorkshopContent(workshop.copy(models = nano, notes = mapOf("cohere-transcribe-2.0-nano-Q4_K_M _1_.gguf" to EarNote(9, Trial(36, 39)))), withTrial, WorkshopActions())
    }

    private val withTrial = ModelActions(tryOut = { }, listenAlong = { _, _ -> }, judge = { })
    private val both = Sample.models + ModelFile(ModelKind.Speech, Sample.sized("cohere-transcribe-2.0-nano-Q4_K_M.gguf", 334_728_224), false, sharp = true)

    /** Both are here and have worked: each says how long it took on this phone. */
    @Test fun workshopBoth() = shot(
        "workshop-both",
        then = {
            says("Εδώ θέλει 27\u00A0δευτερόλεπτα για κάθε λεπτό που ακούει")
            says("Εδώ θέλει 9\u00A0δευτερόλεπτα για κάθε λεπτό που ακούει")
            says("Στη δοκιμή έγραψε σωστά 38 από τις 39 λέξεις")
            says("Άλλα μοντέλα για δοκιμή")
            says("Πιο αδύναμη ακοή έγραψε 6 συνομιλίες")
            says("Άκουσέ τες ξανά")
            says("Να ακούει μαζί")
        },
    ) {
        WorkshopContent(
            workshop.copy(models = both, dull = 6, notes = mapOf("cohere-transcribe-2.0-Q4_K_M.gguf" to EarNote(27, Trial(38, 40)), "cohere-transcribe-2.0-nano-Q4_K_M.gguf" to EarNote(9))),
            withTrial, WorkshopActions(),
        )
    }

    /** They listen together, and the brain has a say. One touch leaves the brain out, another the second model. */
    @Test fun workshopTogether() {
        val done = ArrayList<String>()
        shot(
            "workshop-together",
            then = {
                says("Ακούει μαζί")
                rule.onNodeWithText("Ακούει μαζί").performScrollTo().performClick()
                rule.onNodeWithText("Κρίνει και ο νους").performScrollTo().performClick()
                assertEquals(listOf("cohere-transcribe-2.0-nano-Q4_K_M.gguf false", "judge false"), done)
            },
        ) {
            WorkshopContent(
                workshop.copy(models = both, settings = Settings(language = "el", council = setOf("cohere-transcribe-2.0-nano-Q4_K_M.gguf"))),
                ModelActions(tryOut = { }, listenAlong = { model, listens -> done += "${model.name} $listens" }, judge = { done += "judge $it" }), WorkshopActions(),
            )
        }
    }

    /** Two minds think along with the one in use. For a fourth there is no place, and the app says so. */
    @Test fun workshopMinds() {
        val done = ArrayList<String>()
        val messages = Messages()
        val own = listOf("gemma-4-E4B-it-qat-UD-Q4_K_XL.gguf", "NVIDIA-Nemotron-3.5-Bolt-E4B-UD-Q4_K_XL.gguf", "Qwen3.5-9B-Q4_0.gguf", "gemma-4-E2B-it-qat-UD-Q4_K_XL.gguf")
            .map { name -> ModelFile(ModelKind.Chat, Sample.sized(name, Recommended.all.single { it.fileName == name }.bytes), name.startsWith("gemma-4-E4B")) }
        shot(
            "workshop-minds",
            then = {
                says("Να σκέφτεται μαζί")
                rule.onNodeWithText("Να σκέφτεται μαζί").performSemanticsAction(SemanticsActions.OnClick)
                assertEquals(emptyList<String>() to "Μαζί σκέφτονται το πολύ τρεις. Βγάλε πρώτα έναν από τους άλλους.", done to messages.current?.text)
                rule.onAllNodesWithText("Σκέφτεται μαζί")[0].performSemanticsAction(SemanticsActions.OnClick)
                assertEquals(listOf("${own[1].name} false"), done)
                rule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1_500f) }
                rule.mainClock.advanceTimeBy(1_500)
                Shots.take(rule, "workshop-minds-below")
                // What is not here yet is suggested.
                says("Gemma 4 · 12B · 6,7\u00A0GB")
            },
        ) {
            CompositionLocalProvider(LocalMessages provides messages) {
                WorkshopContent(
                    workshop.copy(models = Sample.models.take(1) + own, settings = Settings(language = "el", minds = setOf(own[1].name, own[2].name))),
                    ModelActions(thinkAlong = { model, thinks -> done += "${model.name} $thinks" }), WorkshopActions(),
                )
            }
        }
    }

    /** One of them does not work on this phone, and the other one is being tried. */
    @Test fun workshopTrying() {
        val messages = Messages()
        val asked = mutableListOf<ModelFile>()
        var trying by mutableStateOf<Trying?>(Trying("cohere-transcribe-2.0-nano-Q4_K_M.gguf", 0.6f))
        shot(
            "workshop-trying",
            then = {
                says("Όσο άκουγε, η εφαρμογή έκλεισε απότομα. Μάλλον δεν του φτάνει η μνήμη του κινητού")
                // What the app does about it, and the way out, stand where the reason stands.
                says("Όσο υπάρχει άλλο μοντέλο ακοής, δεν του δίνω συνομιλία πριν περάσει τη δοκιμή («Δοκιμή ξανά»).")
                // Another copy of its file would not mend that: it is not offered for download once more.
                says("Cohere Transcribe 2 · 1,4\u00A0GB", times = 0)
                says("Ακούει τρεις έτοιμες προτάσεις…")
                // One at a time: until it is over, no other trial begins, and the app says why. A touch does not choose the model either.
                rule.onNodeWithText("Δοκιμή ξανά").performSemanticsAction(SemanticsActions.OnClick)
                assertEquals(0 to "Τώρα έχω άλλη δουλειά. Δοκίμασε μόλις τελειώσω.", asked.size to messages.current?.text)
                trying = null
                rule.mainClock.advanceTimeBy(1_000)
                says("Ακούει τρεις έτοιμες προτάσεις…", times = 0)
                rule.onNodeWithText("Δοκιμή").performSemanticsAction(SemanticsActions.OnClick)
                assertEquals(listOf("cohere-transcribe-2.0-nano-Q4_K_M.gguf"), asked.map { it.name })
            },
        ) {
            CompositionLocalProvider(LocalMessages provides messages) {
                WorkshopContent(
                    workshop.copy(models = both, notes = mapOf("cohere-transcribe-2.0-Q4_K_M.gguf" to EarNote(trial = Trial(end = Trial.End.Fatal))), trying = trying),
                    ModelActions(tryOut = { asked += it }, activate = { error("Nobody has chosen it") }), WorkshopActions(),
                )
            }
        }
    }

    /** The file of one of them is damaged: under it stands that it has to be fetched again, and the way to it is offered once more. */
    @Test fun workshopDamaged() = shot(
        "workshop-damaged",
        then = {
            says("Το αρχείο του δεν διαβάζεται. Κατέβασε ξανά το αρχείο του, ή διάλεξε άλλο.")
            says("Cohere Transcribe 2 · 1,4\u00A0GB")
            says("Cohere Transcribe 2 Nano · 335", times = 0)
        },
    ) {
        WorkshopContent(workshop.copy(models = both, notes = mapOf("cohere-transcribe-2.0-Q4_K_M.gguf" to EarNote(trial = Trial(end = Trial.End.Unreadable, light = true)))), withTrial, WorkshopActions())
    }

    /** The app has found out which pieces are damaged. What it found can be copied, for whoever makes the app. */
    @Test fun workshopDamagedPieces() {
        val messages = Messages()
        shot(
            "workshop-damaged-pieces",
            then = {
                says("Το αρχείο του χάλασε στη λήψη: 3 από τα 84 κομμάτια του είναι λάθος.")
                says("Cohere Transcribe 2 · 1,4\u00A0GB")
                rule.onNodeWithText("Αντιγραφή στοιχείων").performSemanticsAction(SemanticsActions.OnClick)
                assertEquals("Αντέγραψα τι έχει βρεθεί για αυτό. Δεν έχει μέσα τίποτα από τις συνομιλίες σου.", messages.current?.text)
                val clipboard = ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(android.content.ClipboardManager::class.java)
                assertEquals("everything about it", clipboard.primaryClip!!.getItemAt(0).text)
            },
        ) {
            CompositionLocalProvider(LocalMessages provides messages) {
                val note = EarNote(trial = Trial(3, 9, pieces = 84, hurt = 3), details = "everything about it")
                WorkshopContent(workshop.copy(models = both, notes = mapOf("cohere-transcribe-2.0-Q4_K_M.gguf" to note)), withTrial, WorkshopActions())
            }
        }
    }

    /** The file is right: nobody is sent to fetch it again. */
    @Test fun workshopRightFile() = shot(
        "workshop-right-file",
        then = {
            says("Το αρχείο του είναι σωστό, μην το κατεβάσεις ξανά.")
            says("Cohere Transcribe 2 · 1,4\u00A0GB", times = 0)
            says("Δεν τα κατάφερε. Ακούει ξανά, με άλλον τρόπο…")
        },
    ) {
        val notes = mapOf("cohere-transcribe-2.0-Q4_K_M.gguf" to EarNote(trial = Trial(3, 9, light = true, pieces = 84), details = "x"))
        WorkshopContent(workshop.copy(models = both, notes = notes, trying = Trying("cohere-transcribe-2.0-nano-Q4_K_M.gguf", 0.3f, Trying.Step.OtherWay)), withTrial, WorkshopActions())
    }

    /** A language that only Whisper knows: it is the one that is offered first, and nothing is said about mistakes that were counted in Greek. */
    @Test fun workshopForeign() = shot(
        "workshop-foreign",
        then = {
            says("Whisper Large v3 Turbo · 574\u00A0MB")
            says("στις 100 λέξεις", times = 0)
            says("σαν από τρία μέτρα μακριά", times = 0)
            says("Κι άλλα για δοκιμή")
        },
    ) { WorkshopContent(workshop.copy(settings = Settings(language = "sq")), ModelActions(), WorkshopActions()) }

    /** One conversation was written by a weaker ear: the card speaks of one. */
    @Test fun workshopOne() = shot(
        "workshop-one",
        then = {
            says("Πιο αδύναμη ακοή έγραψε 1 συνομιλία")
            says("να την ξανακούσω και να τη γράψω σωστότερα")
            says("Άκουσέ την ξανά")
            says("Άκουσέ τες ξανά", times = 0)
            says("να τις ξανακούσω", times = 0)
            // Nothing has been tried yet, and nothing can be from here: nothing is said about it.
            says("Στη δοκιμή", times = 0)
            says("Δοκιμή", times = 0)
        },
    ) { WorkshopContent(workshop.copy(dull = 1), ModelActions(), WorkshopActions()) }

    @Test fun workshopRehearing() = shot("workshop-rehearing") { WorkshopContent(workshop.copy(importing = ModelImport(1f, arrived = true), dull = 14), ModelActions(), WorkshopActions()) }

    @Test fun workshopHearingOneAgain() = shot("workshop-hearing-one-again") { WorkshopContent(workshop.copy(again = 1), ModelActions(), WorkshopActions()) }

    @Test fun workshopHearingAgain() = shot("workshop-hearing-again") { WorkshopContent(workshop.copy(again = 9), ModelActions(), WorkshopActions()) }

    @Test fun workshopPoorGreek() = shot("workshop-poor-greek") {
        WorkshopContent(workshop.copy(engine = LlmState.Ready(loaded.copy(piecesPerGreekLetter = 1.27f))), ModelActions(), WorkshopActions())
    }

    /** While a conversation is being written down, a trial has to wait. */
    @Test fun workshopListening() {
        val messages = Messages()
        shot(
            "workshop-listening",
            then = {
                rule.onNodeWithText("Δοκιμή").performSemanticsAction(SemanticsActions.OnClick)
                assertEquals("Τώρα έχω άλλη δουλειά. Δοκίμασε μόλις τελειώσω.", messages.current?.text)
            },
        ) {
            CompositionLocalProvider(LocalMessages provides messages) { WorkshopContent(workshop.copy(listening = true), ModelActions(tryOut = { error("It has to wait") }), WorkshopActions()) }
        }
    }

    @Test fun workshopTesting() = shot("workshop-testing") { WorkshopContent(workshop.copy(testingGpu = true), ModelActions(), WorkshopActions()) }

    private fun initiation(step: Int) = shot("initiation-$step", dim = if (step == 0) 0.15f else 0.45f) {
        InitiationContent(step, {}, null, WorkshopState(emptyList()), ModelActions(), Allowed(true, false), InitiationActions())
    }

    @Test fun initiation0() = initiation(0)
    @Test fun initiation1() = initiation(1)
    @Test fun initiation2() = initiation(2)

    /** The first models have just arrived, and the hearing one shows at once whether it works on this phone. */
    @Test fun initiationTried() = shot(
        "initiation-tried", dim = 0.45f,
        then = {
            says("Στη δοκιμή έγραψε σωστά 38 από τις 39 λέξεις")
            says("Στη δοκιμή ένα μοντέλο ακούει τρεις ελληνικές προτάσεις")
        },
    ) {
        InitiationContent(
            2, {}, null, WorkshopState(Sample.models, notes = mapOf(Sample.models.first { it.kind == ModelKind.Speech }.name to EarNote(27, Trial(38, 40)))), ModelActions(), Allowed(true, false), InitiationActions(),
        )
    }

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

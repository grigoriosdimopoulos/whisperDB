package com.whisperlm.app

import com.whisperlm.app.core.settings.Settings
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Heard
import com.whisperlm.app.ml.whisper.Doubt
import com.whisperlm.app.ml.whisper.Reading
import com.whisperlm.app.ml.whisper.Readings
import com.whisperlm.app.ml.whisper.Transcript
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.Word
import com.whisperlm.app.processing.Council
import com.whisperlm.app.processing.Progress
import com.whisperlm.app.processing.Stage
import com.whisperlm.app.processing.Witness
import com.whisperlm.app.ui.screens.dialogue.councilOf
import com.whisperlm.app.ui.screens.hearing.describe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What several hearing models and the brain settle together. */
class CouncilTest {
    private fun words(text: String, from: Long = 0, sure: Float = 0.9f, strange: Set<String> = emptySet()) =
        text.split(' ').mapIndexed { i, word -> Word(from + i * 300L, from + i * 300L + 280, " $word", sure, word.trim(',', '.') in strange) }

    private fun segment(text: String, from: Long = 0, strange: Set<String> = emptySet()) =
        words(text, from, strange = strange).let { TranscriptSegment(it.first().startMs, it.last().endMs, it) }

    private fun transcript(segments: List<TranscriptSegment>, doubts: List<Doubt> = emptyList()) = Transcript("el", segments, emptyList(), "large.gguf", null, doubts)

    private val Transcript.text get() = segments.joinToString(" ") { it.text }

    private val opening = segment("Καλημέρα σε όλους.")
    private val heardFirst = segment("Ήρθε ο πωλητής χθες το βράδυ.", 5_000)
    private val heardToo = segment("Ήρθε ο πολίτης χθες το βράδυ.", 5_000)
    private val closing = segment("Αυτά είχα να πω.", 12_000)

    private fun inDoubt(score: Float) = transcript(listOf(opening, heardFirst, closing), listOf(Doubt(1, listOf(Reading(-6f, listOf(heardFirst)), Reading(score, listOf(heardToo))))))

    @Test fun withoutAnybodyElseTheTextStays() = runBlocking {
        val outcome = Council().settle(inDoubt(-6.1f), emptyList())
        assertEquals("Καλημέρα σε όλους. Ήρθε ο πωλητής χθες το βράδυ. Αυτά είχα να πω.", outcome.transcript.text)
        assertEquals(0, outcome.changes)
        assertFalse(outcome.judged)
    }

    @Test fun aWitnessTipsTheBalanceAndNoMore() = runBlocking {
        val witness = Witness(words("Ήρθε ένας πολίτης χθες το βράδυ", 5_100), Council.SHARP_SAY)
        val close = Council().settle(inDoubt(-6.2f), listOf(witness))
        assertEquals("What was said around it stays where it was", "Καλημέρα σε όλους. Ήρθε ο πολίτης χθες το βράδυ. Αυτά είχα να πω.", close.transcript.text)
        assertEquals(1, close.changes)
        assertEquals("One that writes has good reasons for what it is sure of", 0, Council().settle(inDoubt(-7f), listOf(witness)).changes)
        val elsewhere = Witness(words("Ήρθε ένας πολίτης χθες το βράδυ", 60_000), Council.SHARP_SAY)
        assertEquals("What was said a minute later has nothing to do with it", 0, Council().settle(inDoubt(-6.2f), listOf(elsewhere)).changes)
    }

    @Test fun theBrainSaysWhatMakesSenseAfterWhatWasSaidBefore() = runBlocking {
        val asked = ArrayList<Pair<String, List<String>>>()
        fun brain(second: Float): suspend (String, List<String>) -> FloatArray? = { before, texts -> asked += before to texts; floatArrayOf(-80f, second) }
        val moved = ArrayList<Float>()
        val outcome = Council(brain(-60f)).settle(inDoubt(-7f), emptyList()) { moved += it }
        asked.removeFirst().let { (before, texts) ->
            assertEquals("Καλημέρα σε όλους.", before)
            assertEquals(listOf(" Ήρθε ο πωλητής χθες το βράδυ.", " Ήρθε ο πολίτης χθες το βράδυ."), texts)
        }
        assertEquals("Καλημέρα σε όλους. Ήρθε ο πολίτης χθες το βράδυ. Αυτά είχα να πω.", outcome.transcript.text)
        assertTrue(outcome.judged)
        assertEquals(listOf(1f), moved)
        assertEquals("A little more sense is no reason to doubt the ear", 0, Council(brain(-77f)).settle(inDoubt(-7f), emptyList()).changes)
        assertEquals(1, asked.size)
        assertEquals("What it could not help it need not read", 0, Council(brain(-60f)).settle(inDoubt(-8.5f), emptyList()).changes)
        assertEquals(1, asked.size)
    }

    @Test fun theBrainDoesNotPreferWhatIsShorter() = runBlocking {
        val own = segment("Εσύ είσαι αυτός που αποφασίζει.")
        val shorter = segment("Είσαι αυτός που αποφασίζει.")
        suspend fun changes(first: Float, second: Float) =
            Council { _, _ -> floatArrayOf(first, second) }.settle(transcript(listOf(own), listOf(Doubt(0, listOf(Reading(-1f, listOf(own)), Reading(-1.4f, listOf(shorter)))))), emptyList()).changes
        assertEquals("A word less is always more likely", 0, changes(-30f, -26f))
        assertEquals("One that makes no sense costs much more than the others", 1, changes(-38f, -26f))
    }

    @Test fun aBrainThatDoesNotAnswerIsNotAskedForEver() = runBlocking {
        var asked = 0
        val many = (0 until 6).map { segment("Ήρθε ο πωλητής χθες.", it * 5_000L) }
        val doubts = many.mapIndexed { i, own -> Doubt(i, listOf(Reading(-1f, listOf(own)), Reading(-2f, listOf(segment("Ήρθε ο πολίτης χθες.", own.startMs))))) }
        val outcome = Council { _, _ -> asked++; null }.settle(transcript(many, doubts), emptyList())
        assertEquals(2, asked)
        assertFalse(outcome.judged)
        assertEquals(many, outcome.transcript.segments)
    }

    @Test fun commasAreNoDoubt() = runBlocking {
        var asked = 0
        val own = segment("Ναι, το θέλω.")
        Council { _, _ -> asked++; null }.settle(transcript(listOf(own), listOf(Doubt(0, listOf(Reading(-1f, listOf(own)), Reading(-1f, listOf(segment("Ναι το θέλω"))))))), emptyList())
        assertEquals(0, asked)
    }

    @Test fun aWordThatDoesNotExistGivesWayToOneThatSoundsAlike() = runBlocking {
        val own = transcript(listOf(segment("Είναι ένα συνέστημα, λέει.", strange = setOf("συνέστημα"))))
        assertTrue(own.unsure)
        val outcome = Council().settle(own, listOf(Witness(words("Είναι ένα συναίσθημα. Λέει"), Council.SHARP_SAY)))
        assertEquals("Είναι ένα συναίσθημα, λέει.", outcome.transcript.text)
        assertEquals(1, outcome.changes)
        assertFalse(outcome.transcript.unsure)

        assertEquals("One that sounds different is another word", 0, Council().settle(own, listOf(Witness(words("Είναι ένα πρόβλημα, λέει"), Council.SHARP_SAY))).changes)
        assertEquals("One that does not exist either is no help", 0, Council().settle(own, listOf(Witness(words("Είναι ένα συνέσθημα λέει", strange = setOf("συνέσθημα")), Council.SHARP_SAY))).changes)
        assertEquals("One that was only guessed", 0, Council().settle(own, listOf(Witness(words("Είναι ένα συναίσθημα λέει", sure = 0.3f), Council.SHARP_SAY))).changes)
        assertEquals("One from another place", 0, Council().settle(own, listOf(Witness(words("συναίσθημα", 9_000), Council.SHARP_SAY))).changes)
    }

    @Test fun aNameIsNotTurnedIntoAnotherOne() = runBlocking {
        val own = transcript(listOf(segment("Ήρθε ο Παπαδάκος χθες.", strange = setOf("Παπαδάκος"))))
        assertEquals(0, Council().settle(own, listOf(Witness(words("Ήρθε ο Παπαδάκης χθες"), Council.SHARP_SAY))).changes)
        assertEquals("Ήρθε ο Παππαδάκως χθες.", Council().settle(own, listOf(Witness(words("Ήρθε ο Παππαδάκως χθες"), Council.SHARP_SAY))).transcript.text)
    }

    @Test fun differencesAreCountedWhereTheTextFitsBest() {
        fun apart(a: String, b: String) = Council.apart(a.split(' '), b.split(' '))
        assertEquals(0, apart("ο κοσμοσ", "ολοσ ο κοσμοσ γελα"))
        assertEquals(1, apart("ο κοσμοσ κλαιει", "ολοσ ο κοσμοσ γελα"))
        assertEquals(2, apart("α β", "γ"))
        assertEquals(1f, Council.alike("politis", "politis"), 0f)
        assertEquals(0f, Council.alike("abc", "xyz"), 0f)
    }

    @Test fun theOtherReadingsOfAPieceStayWithIt() {
        val readings = Readings()
        readings.add(opening, 0, 0, -1f)
        readings.add(heardFirst, 1, 0, -2f)
        readings.add(closing, 1, 0, -2f)
        readings.add(heardToo, 1, 1, -3f)
        readings.add(closing, 1, 1, -3f)
        readings.add(heardFirst, 1, 2, -4f)
        readings.add(heardToo, 7, 1, -4f) // nothing was written down for this piece
        assertEquals(listOf(opening, heardFirst, closing), readings.segments)
        assertEquals(listOf(Doubt(1, listOf(Reading(-2f, listOf(heardFirst, closing)), Reading(-3f, listOf(heardToo, closing)), Reading(-4f, listOf(heardFirst))))), readings.doubts())
    }

    @Test fun whoHadASayIsRememberedAndTold() {
        val heard = Heard(100, 90, 80, 0, 1, 0, 12, -50, -30, clear = true, twice = false, wordsMs = 9, along = 2, judged = true, settled = 3)
        assertEquals(heard, Heard.decode(heard.encoded()))
        val before = "1 100 90 80 0 1 0 12 -50 -30 1 0 0 0 9 0"
        assertEquals("From before there was a council", heard.copy(along = 0, judged = false, settled = 0), Heard.decode(before))
        val dialogue = Dialogue(1, "", null, 0, 0, "el", DialogueState.Ready, emptyList(), emptyList(), heard = heard)
        assertEquals("Για τα αμφίβολα ρωτήθηκαν: 2 άλλα μοντέλα ακοής και ο νους · άλλαξαν 3 σημεία", councilOf(dialogue))
        assertEquals("Για τα αμφίβολα ρωτήθηκαν: ο νους · δεν άλλαξε τίποτα", councilOf(dialogue.copy(heard = heard.copy(along = 0, settled = 0))))
        assertEquals("Για τα αμφίβολα ρωτήθηκαν: 1 άλλο μοντέλο ακοής · άλλαξε 1 σημείο", councilOf(dialogue.copy(heard = heard.copy(along = 1, judged = false, settled = 1))))
        assertNull(councilOf(dialogue.copy(heard = heard.copy(along = 0, judged = false))))
    }

    @Test fun theBrainJudgesWhenSeveralListenUnlessSomebodySaysNo() {
        assertFalse(Settings().judges)
        assertTrue(Settings(council = setOf("a.gguf")).judges)
        assertFalse("The one in use does not listen along with itself", Settings(whisperModel = "a.gguf", council = setOf("a.gguf")).judges)
        assertFalse(Settings(council = setOf("a.gguf"), judge = false).judges)
        assertTrue(Settings(judge = true).judges)
    }

    @Test fun theWorkOfAllIsOneWay() {
        val parts = listOf(Progress(Stage.Words, 0f, until = 0.45f), Progress(Stage.Words, 1f, until = 0.45f), Progress(Stage.Words, 0f, along = "Whisper", from = 0.45f, until = 0.9f), Progress(Stage.Words, 1f, judging = true, from = 0.9f))
        assertArrayEquals(floatArrayOf(0.2f, 0.551f, 0.551f, 0.98f), parts.map { it.overall }.toFloatArray(), 1e-4f)
        assertEquals("Ακούει και το Whisper… 0%", parts[2].describe())
        assertEquals("Ο νους κρίνει τα αμφίβολα… 100%", parts[3].describe())
    }
}

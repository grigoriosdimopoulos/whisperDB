package com.whisperlm.app

import com.whisperlm.app.memory.Excerpt
import com.whisperlm.app.memory.Keeper
import com.whisperlm.app.memory.MemoryIndex
import com.whisperlm.app.memory.MemoryLine
import com.whisperlm.app.memory.PromptBuilder
import com.whisperlm.app.memory.Recall
import com.whisperlm.app.memory.Recalled
import com.whisperlm.app.memory.Wish
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is understood of a question, and what the model then gets to read. */
class RecallTest {
    private val today = LocalDate.of(2026, 12, 31) // a Thursday

    private fun talk(id: Long, title: String, date: LocalDate, time: LocalTime, vararg said: String): List<MemoryLine> = said.mapIndexed { i, line ->
        val (name, text) = line.split(": ", limit = 2)
        val at = date.atTime(time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        MemoryLine(id, title, at, i * 5_000L, i * 5_000L + 4_000, name, PEOPLE.entries.firstOrNull { it.value == name }?.key, text)
    }

    private val lines =
        talk(1, "Πρωινή συνομιλία, Τρίτη, 10:15", today.minusDays(9), LocalTime.of(10, 15), "Νίκος: Μίλησα με τον πελάτη στη Λάρισα και θέλει την προσφορά γραμμένη.", "Εγώ: Μέχρι πότε τη θέλει;", "Νίκος: Μέχρι τις δεκαπέντε Ιανουαρίου το αργότερο.") +
            talk(2, "Μεσημεριανή συνομιλία, Πέμπτη, 13:05", today.minusDays(7), LocalTime.of(13, 5), "Κώστας: Για το Μέτσοβο βρήκα ξενοδοχείο με ογδόντα πέντε ευρώ τη βραδιά.", "Εγώ: Με τίνος αυτοκίνητο θα πάμε;", "Κώστας: Με της Ελένης.") +
            talk(3, "Απογευματινή συνομιλία, Τετάρτη, 17:20", today.minusDays(1), LocalTime.of(17, 20), "Φωνή Α: Το αμάξι σου θέλει τακάκια και δίσκους.", "Εγώ: Πότε θα είναι έτοιμο;", "Φωνή Α: Τη Δευτέρα το απόγευμα, περιμένω ανταλλακτικά.") +
            talk(4, "Απογευματινή συνομιλία, Πέμπτη, 18:38", today, LocalTime.of(18, 38), "Φωνή Α: Η Μαρία θα έρθει κατά τις εννιά με τα παιδιά.", "Φωνή Β: Τη βασιλόπιτα θα τη φέρει ο Γιάννης από τον φούρνο.")
    private val recall = Recall(MemoryIndex(lines), lines, PEOPLE)

    private fun ask(question: String, previous: String? = null, before: Long? = null) = recall.recall(question, listOfNotNull(previous), before, today = today)
    private fun Recalled.from() = excerpts.map { it.dialogueId }.distinct()

    private val length = { e: Excerpt -> e.lines.sumOf { it.text.length } }

    @Test fun aConversationThatWasJustWrittenDownIsKnown() = runTest {
        val stored = MutableStateFlow(lines.filter { it.dialogueId < 4 })
        val keeper = Keeper(stored, MutableStateFlow(PEOPLE))
        val before = keeper.recall()
        assertTrue(before.whole(4).excerpts.isEmpty())
        assertSame("nothing has changed, so nothing is put in order again", before, keeper.recall())
        stored.value = lines
        val after = keeper.recall()
        assertNotSame(before, after)
        assertEquals(listOf(4L), after.whole(4).from())
        assertEquals(4L, after.recall(SUMMARY, today = today).about)
    }

    @Test fun whoAsksWhoOrWhenWantsNoOverview() {
        for ((question, from) in mapOf("Ποιος δεν θα πιει απόψε;" to listOf(4L), "Με ποιον μίλησα χθες;" to listOf(3L), "Πότε μίλησα με τον Νίκο;" to listOf(1L))) {
            assertEquals(question, Wish.Answer to from, ask(question).let { it.wish to it.from() })
        }
        assertEquals("after a summary as well", Wish.Answer to listOf(4L), ask("Ποιος δεν θα πιει απόψε;", SUMMARY, before = 4L).let { it.wish to it.from() })
        for (question in listOf("Και γιατί;", "Και χθες;")) assertEquals(question, Wish.Answer to "Ποιος δεν θα πιει απόψε;", ask(question, "Ποιος δεν θα πιει απόψε;").let { it.wish to it.after })
        assertEquals("the day as a whole", Wish.Overview, ask("Και χθες;", "Τι είπαμε σήμερα;").wish)
        for (question in listOf("Τι είπαμε χθες;", "Ποια θέματα συζητήσαμε χθες;")) assertEquals(question, Wish.Overview to listOf(3L), ask(question).let { it.wish to it.from() })
    }

    @Test fun aSummaryOfTheConversationWithThatTitle() {
        val found = ask(SUMMARY)
        assertEquals(Wish.Summary to 4L, found.wish to found.about)
        assertEquals(listOf(4L), found.from())
        // «Πέμπτη» stands in the title, and is not the Thursday before: that was another conversation.
        val again = recall.recall(SUMMARY, today = today.plusDays(1))
        assertEquals(Wish.Summary to 4L, again.wish to again.about)
    }

    @Test fun theLastOneAndTheOneBefore() {
        for (question in listOf("Κάνε μου σύνοψη της τελευταίας συνομιλίας", "Τι είπαμε στην τελευταία συνομιλία;", "κανε μου μια περιληψη", "Κάνε μια σύντομη σύνοψη της σημερινής συνομιλίας")) {
            ask(question).let { assertEquals(question, Wish.Summary to 4L, it.wish to it.about) }
        }
        for (question in listOf("Σύνοψη της προηγούμενης συνομιλίας", "περίληψη της χθεσινής συζήτησης", "Τι συζητήσαμε στην προτελευταία συνομιλία;")) {
            val found = ask(question, previous = SUMMARY, before = 4)
            assertEquals(question, Wish.Summary to 3L, found.wish to found.about)
        }
        // Without one that was talked about, «προηγούμενη» is the last one there is.
        assertEquals(4L, ask("Σύνοψη της προηγούμενης συνομιλίας").about)
    }

    @Test fun afterASummaryTheNextQuestionIsAboutTheSameConversation() {
        val who = ask("Και ποιος θα φέρει τη βασιλόπιτα;", previous = SUMMARY, before = 4)
        assertEquals(Wish.Answer to 4L, who.wish to who.about)
        assertEquals("a short one is read as a whole", 2, who.excerpts.single().lines.size)
        assertEquals("and so does a question that leans on it", 4L, ask("Και τι ώρα;", previous = SUMMARY, before = 4).about)
        assertEquals("even in a word that others have said", 4L, ask("Και το αυτοκίνητο;", previous = SUMMARY, before = 4).about)
        val other = ask("Πόσο κάνει το ξενοδοχείο;", previous = SUMMARY, before = 4)
        assertEquals("what it says nothing about is looked for everywhere", listOf(2L), other.from())
    }

    @Test fun aShortQuestionGoesOnFromTheOneBefore() {
        val earlier = listOf("Γεια σου", "Πόσο κάνει το ξενοδοχείο;")
        for (questions in listOf(earlier, earlier + "Και πού;", earlier + "Και πού;" + "Ευχαριστώ")) {
            val found = recall.recall("Και με ποιον;", questions, today = today)
            assertEquals("$questions", listOf(2L), found.from())
            assertEquals("Πόσο κάνει το ξενοδοχείο;", found.after)
        }
        val hotel = "Πόσο κάνει το ξενοδοχείο;"
        for (short in listOf("Και πού;", "Γιατί;", "Τι ώρα θα φύγουμε;", "Ποιος θα το πληρώσει;", "Και η ταβέρνα;", "Έχει γκαράζ;", "και ο κώστας")) assertEquals(short, hotel, ask(short, previous = hotel).after)
        for (clear in listOf("Πότε θα είναι έτοιμο το αμάξι;", "Και πότε θα είναι έτοιμο το αμάξι;", "Ποιος θα φέρει τη βασιλόπιτα;", "Τι είπε ο Νίκος;", "Τι είπαμε χθες;", "Τι κάνεις;", "Ευχαριστώ πολύ!")) assertEquals(clear, null, ask(clear, previous = hotel).after)
        val other = recall.recall("Και ο Κώστας;", listOf("Τι είπε ο Νίκος για το αυτοκίνητο;"), today = today)
        assertEquals("another person, the same question", 2L, other.excerpts.first().dialogueId)
        assertEquals(Wish.Chat, recall.recall("Και με ποιον;", listOf("Γεια σου"), today = today).wish)
    }

    @Test fun whatAPersonSaidLately() {
        val found = ask("Νίκος: τι είπε τελευταία;")
        assertEquals(Wish.Overview, found.wish)
        assertEquals(listOf(1L), found.from())
    }

    @Test fun aDayAndEverything() {
        assertEquals(listOf(4L), ask("Τι είπαμε σήμερα;").from())
        assertEquals(listOf(3L), ask("Τι είπαμε χθες;").from())
        val all = ask("Για ποια θέματα μιλήσαμε;")
        assertEquals(Wish.Overview, all.wish)
        assertEquals("in the order in which they were", listOf(1L, 2L, 3L, 4L), all.from())
        assertEquals("the latest ones when there is no room for all", listOf(3L, 4L), all.within(800, length = { 400 }).map { it.dialogueId })
    }

    @Test fun otherWordsForTheSameThing() {
        assertTrue(3L in ask("Πότε θα είναι έτοιμο το αυτοκίνητο;").from())
        assertEquals("a name is only a name", listOf(1L), Recall(MemoryIndex(lines), lines, mapOf(1L to "Νίκος")).recall("Τι είπε ο Νίκος για την προσφορά;", today = today).from())
    }

    @Test fun theSecondLookIsAtWhatWasSaidLast() {
        val read = ask("Πότε θα γυρίσουμε από το Μέτσοβο;").excerpts
        assertEquals(listOf(2L), read.map { it.dialogueId })
        val second = recall.latest(read)
        assertEquals("all but what was read, in the order in which it was said", listOf(1L, 3L, 4L), second.from())
        assertEquals("the latest ones when there is no room for all", listOf(3L, 4L), second.within(900, length = { 300 }).map { it.dialogueId }.takeLast(2))
    }

    @Test fun nothingIsMadeUpWhereNothingWasSaid() {
        val empty = Recall(MemoryIndex(emptyList()), emptyList(), emptyMap())
        fun wish(question: String) = empty.recall(question, today = today).let { assertTrue(it.excerpts.isEmpty()); it.wish }
        assertEquals(Wish.Overview, wish("Τι είπαμε χθες;"))
        assertEquals(Wish.Answer, wish("Ποια είναι η πρωτεύουσα της Ιταλίας;"))
        assertEquals(Wish.Chat, wish("Γεια σου, τι κάνεις;"))
        assertTrue(empty.latest(emptyList()).excerpts.isEmpty())
    }

    @Test fun whatCanBeDoneWithoutTheMemory() {
        for (question in listOf("Πώς φτιάχνω μακαρόνια με κιμά;", "πώς να καθαρίσω το χαλί", "Γράψε μου ένα ποίημα για τη θάλασσα", "Πες μου ένα ανέκδοτο", "Μετάφρασε στα αγγλικά: καλημέρα σε όλους", "Πόσο κάνει 17 επί 23;", "12*7")) {
            assertTrue(question, ask(question).free)
        }
        for (question in listOf("Πώς πήγε το ραντεβού;", "Πες μου τι ώρα έρχεται η Μαρία", "Πότε έχει γενέθλια ο Κώστας;", "Πόσο κάνει το ξενοδοχείο;", "Ποιος θα φέρει τη βασιλόπιτα;", "Πώς τα πάει ο Νίκος;")) {
            assertFalse(question, ask(question).free)
        }
    }

    @Test fun aLongConversationIsReadInParts() {
        val long = (0 until 400).map { MemoryLine(9, "", 0, it * 5_000L, it * 5_000L + 4_000, "Φωνή Α", null, "Αυτή είναι η πρόταση με αριθμό $it από μια μεγάλη συζήτηση.") }
        val parts = Recall(MemoryIndex(long), long, emptyMap()).parts(9, 4_000, length)
        assertEquals("nothing is left out", long, parts.flatMap { it.lines })
        assertTrue(parts.size in 6..8 && parts.all { length(it) <= 4_000 })
    }

    @Test fun anAnswerThatSaysNothingIsRecognisedWhileItIsWritten() {
        for (begun in listOf("", "Δεν", "Δεν το θυ", "«Δεν το θυμάμαι από τις συνομιλίες μας.»", " Δεν το θυμάμαι.")) assertTrue(begun, PromptBuilder.mayAdmitIgnorance(begun))
        for (answer in listOf("Δεν πάμε", "Δεν το θέλει", "Στις εννιά.", "Ο Γιάννης")) assertFalse(answer, PromptBuilder.mayAdmitIgnorance(answer))
        for (nothing in listOf("Δεν αναφέρεται πότε θα πάμε στα χιόνια.", "Στα αποσπάσματα δεν λένε κάτι για αυτό.", "Δεν υπάρχουν σχετικές πληροφορίες.", "δεν έχω πρόσβαση σε πληροφορίες.", "Δεν λένε τίποτα για αυτό.")) {
            assertTrue(nothing, PromptBuilder.admitsIgnorance(nothing))
            for (i in nothing.indices) assertTrue(nothing.take(i), PromptBuilder.mayAdmitIgnorance(nothing.take(i)))
        }
        for (answer in listOf("Δεν έχει κλείσει ακόμα το ξενοδοχείο.", "Δεν έχω χρήματα για διακοπές.", "Τα αποσπάσματα λένε ότι θα έρθει στις 9.", "Δεν υπάρχει γκαράζ.", "Δεν θα πάμε.")) {
            assertFalse(answer, PromptBuilder.admitsIgnorance(answer))
        }
    }

    private companion object {
        const val SUMMARY = "Κάνε μου μια σύντομη σύνοψη της συνομιλίας «Απογευματινή συνομιλία, Πέμπτη, 18:38»."
        val PEOPLE = mapOf(1L to "Νίκος", 2L to "Εγώ", 3L to "Κώστας")
    }
}

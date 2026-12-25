package com.whisperlm.app

import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Speaker
import com.whisperlm.app.memory.MemoryIndex
import com.whisperlm.app.memory.MemoryLine
import com.whisperlm.app.memory.Recall
import com.whisperlm.app.memory.Search
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The search field above the conversations. */
class SearchTest {
    private fun dialogue(id: Long, title: String, vararg names: String?) = Dialogue(
        id, title, null, id * 1_000_000, 60_000, "el", DialogueState.Ready, emptyList(), names.mapIndexed { i, name -> Speaker(i, name?.let { i + 1L }, name) },
    )

    private fun line(dialogue: Long, n: Int, text: String) = MemoryLine(dialogue, "", dialogue * 1_000_000, n * 5_000L, n * 5_000L + 4_000, "Φωνή Α", null, text)

    private val dialogues = listOf(dialogue(3, "Διακοπές", "Νίκος"), dialogue(2, "Σύσκεψη", "Μαρία", null), dialogue(1, "Τηλεφώνημα με τον πατέρα"))
    private val lines = listOf(
        line(1, 0, "Πήρα τα εισιτήρια για το πλοίο."), line(1, 1, "Φεύγουμε στις επτά."),
        line(2, 0, "Το έργο παραδίδεται τον Ιούνιο."), line(2, 1, "Μίλησα με τον προγραμματιστή για το έργο."),
        line(3, 0, "Το πλοίο είχε καθυστέρηση."), line(3, 1, "Στην παραλία είχε πολύ κόσμο."),
    )
    private val search = Search(lines)

    private fun ids(typed: String) = search.find(typed, dialogues).map { it.dialogue.id }

    @Test fun nothingTypedShowsEverythingInItsOrder() = assertEquals(listOf(3L, 2L, 1L), ids("  "))

    @Test fun newestConversationComesFirst() = assertEquals(listOf(3L, 1L), ids("πλοίο"))

    @Test fun quotesTheLine() = assertEquals("Μίλησα με τον προγραμματιστή για το έργο.", search.find("έργο", dialogues).single().line?.text)

    @Test fun findsWhileAWordIsStillBeingTyped() = assertEquals(listOf(2L), ids("προγραμμ"))

    @Test fun accentsAndCapitalsDoNotMatter() = assertEquals(listOf(3L, 1L), ids("ΠΛΟΙΟ"))

    @Test fun findsTheSameWordInAnotherForm() = assertEquals(listOf(3L), ids("παραλίες"))

    @Test fun titlesAndNamesCountWithoutALine() {
        assertEquals(listOf(1L), ids("πατέρα"))
        val named = search.find("μαρια", dialogues).single()
        assertEquals(2L, named.dialogue.id)
        assertNull(named.line)
    }

    @Test fun findsNothingForSomethingNeverSaid() = assertTrue(ids("ελέφαντας").isEmpty())

    @Test fun aLongConversationIsSampledFromItsWholeLength() {
        val long = (0 until 400).map { line(9, it, "Αυτή είναι η πρόταση με αριθμό $it από μια μεγάλη συζήτηση.") }
        val recall = Recall(MemoryIndex(long), long, emptyMap())
        val length = { e: com.whisperlm.app.memory.Excerpt -> e.lines.sumOf { it.text.length } }
        val sample = recall.sample(9, 4_000, length)
        assertTrue(sample.sumOf(length) in 2_000..4_000)
        assertEquals(0L, sample.first().lines.first().startMs)
        assertTrue(sample.last().lines.last().startMs >= 390 * 5_000L)
        // Short enough: all of it, in one piece.
        assertEquals(400, recall.sample(9, 100_000, length).single().lines.size)
        assertTrue(recall.sample(8, 4_000, length).isEmpty())
    }
}

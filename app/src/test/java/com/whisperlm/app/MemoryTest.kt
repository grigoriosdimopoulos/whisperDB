package com.whisperlm.app

import com.whisperlm.app.memory.Excerpt
import com.whisperlm.app.memory.MemoryIndex
import com.whisperlm.app.memory.MemoryLine
import com.whisperlm.app.memory.PromptBuilder
import com.whisperlm.app.memory.Recall
import com.whisperlm.app.memory.TimeExpressions
import com.whisperlm.app.memory.Wish
import com.whisperlm.app.domain.ChatMessage
import com.whisperlm.app.domain.ChatRole
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryTest {
    private val today = LocalDate.of(2026, 5, 14) // a Thursday

    private fun at(date: LocalDate, hour: Int = 12) = date.atTime(LocalTime.of(hour, 0)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun dialogue(id: Long, title: String, date: LocalDate, vararg lines: Triple<Long?, String, String>): List<MemoryLine> =
        lines.mapIndexed { i, (person, name, text) -> MemoryLine(id, title, at(date), i * 5_000L, i * 5_000L + 4_000, name, person, text) }

    private val lines = dialogue(
        1, "Καφές με τη Μαρία", today.minusDays(9),
        Triple(1L, "Μαρία", "Ο γιατρός μού είπε να ξαναπάω την Παρασκευή στις έξι το απόγευμα."),
        Triple(2L, "Εγώ", "Θες να σε πάω εγώ με το αυτοκίνητο;"),
        Triple(1L, "Μαρία", "Ναι, το ιατρείο είναι στο Μαρούσι, δίπλα στον ηλεκτρικό."),
    ) + dialogue(
        2, "Σύσκεψη δουλειάς", today.minusDays(1),
        Triple(3L, "Γιώργος", "Ο προϋπολογισμός για το νέο έργο είναι τριάντα χιλιάδες ευρώ."),
        Triple(2L, "Εγώ", "Η παράδοση πρέπει να γίνει μέχρι τις 20 Ιουνίου."),
        Triple(3L, "Γιώργος", "Τότε θέλουμε έναν ακόμα προγραμματιστή."),
    ) + dialogue(
        3, "Τηλεφώνημα", today.minusDays(40),
        Triple(null, "Φωνή Α", "Η διήκηση ενέκρινε την άδεια για τον Αύγουστο."),
        Triple(2L, "Εγώ", "Τέλεια, θα πάμε στη Νάξο με το πλοίο των εφτά."),
    )
    private val recall = Recall(MemoryIndex(lines), lines, mapOf(1L to "Μαρία", 2L to "Γρηγόρης", 3L to "Γιώργος Παππάς"))

    private fun first(question: String, previous: String? = null) = recall.recall(question, listOfNotNull(previous), today = today).excerpts.firstOrNull()?.dialogueId

    @Test fun findsTheRightConversation() {
        assertEquals(1L, first("Πότε έχει ραντεβού με τον γιατρό η Μαρία;"))
        assertEquals(1L, first("που ειναι το ιατρειο"))
        assertEquals(2L, first("Πόσος είναι ο προϋπολογισμός;"))
        assertEquals(2L, first("Τι είπε ο Γιώργος για το έργο;"))
        assertEquals(3L, first("με τι πλοίο θα πάμε Νάξο;"))
    }

    @Test fun findsWordsThatSpeechRecognitionMisspelled() = assertEquals(3L, first("Τι αποφάσισε η διοίκηση;"))

    @Test fun understandsGreeklish() {
        assertEquals(2L, first("posos einai o proypologismos"))
        assertEquals(1L, first("ti eipe o giatros sti maria"))
    }

    @Test fun findsByTimeAlone() {
        assertEquals(2L, first("Τι είπαμε χθες;"))
        assertEquals(listOf(1L), recall.recall("Τι συζητήσαμε την περασμένη εβδομάδα;", today = today).excerpts.map { it.dialogueId }.distinct())
    }

    @Test fun findsByPersonAlone() = assertEquals(2L, first("Τι είπε ο Γιώργος;"))

    @Test fun followUpQuestionsLeanOnTheQuestionBefore() = assertEquals(1L, first("Και τι ώρα;", previous = "Πότε πάει στον γιατρό η Μαρία;"))

    @Test fun smallTalkSearchesNothing() {
        val result = recall.recall("Γεια σου, τι κάνεις;", today = today)
        assertEquals(Wish.Chat, result.wish)
        assertTrue(result.excerpts.isEmpty())
    }

    @Test fun unknownSubjectsFindNothing() {
        val result = recall.recall("Τι είπαμε για τους ελέφαντες;", today = today)
        assertEquals(Wish.Answer, result.wish)
        assertTrue(result.excerpts.isEmpty())
    }

    @Test fun understandsTime() {
        fun days(question: String) = TimeExpressions.find(question, today)?.days?.let { it.from to it.to }
        assertEquals(today to today, days("τι είπαμε σήμερα"))
        assertEquals(today.minusDays(1).let { it to it }, days("τι έλεγε χτες ο Νίκος"))
        assertEquals(today.minusDays(2).let { it to it }, days("προχθες"))
        assertEquals(LocalDate.of(2026, 5, 12).let { it to it }, days("τι είπαμε την Τρίτη;"))
        assertEquals(LocalDate.of(2026, 5, 7).let { it to it }, days("την Πέμπτη"))
        assertEquals(LocalDate.of(2026, 5, 4) to LocalDate.of(2026, 5, 10), days("την περασμένη εβδομάδα"))
        assertEquals(LocalDate.of(2026, 3, 1) to LocalDate.of(2026, 3, 31), days("τον Μάρτιο"))
        assertEquals(LocalDate.of(2025, 11, 1) to LocalDate.of(2025, 11, 30), days("τον Νοέμβριο"))
        assertEquals(LocalDate.of(2026, 5, 12).let { it to it }, days("στις 12 Μαΐου"))
        assertEquals(LocalDate.of(2025, 12, 24).let { it to it }, days("στις 24 Δεκεμβρίου 2025"))
        assertEquals(LocalDate.of(2026, 5, 10) to LocalDate.of(2026, 5, 12), days("πριν 3 μέρες"))
        assertNull(days("τι χρώμα είναι το αυτοκίνητο"))
    }

    @Test fun promptKeepsTurnsInOrder() {
        val prompt = PromptBuilder("Γρηγόρης", today)
        val history = prompt.history(
            listOf(
                ChatMessage(1, ChatRole.User, "πρώτη"), ChatMessage(2, ChatRole.Assistant, "απάντηση"),
                ChatMessage(3, ChatRole.User, "χωρίς απάντηση"), ChatMessage(4, ChatRole.User, "δεύτερη"), ChatMessage(5, ChatRole.Assistant, "απάντηση 2"),
            ),
            1_000,
        )
        assertEquals(listOf("πρώτη", "απάντηση", "δεύτερη", "απάντηση 2"), history.map { it.content })
        assertEquals(listOf("user", "assistant", "user", "assistant"), history.map { it.role })
        val excerpts = recall.recall("Τι είπε ο γιατρός;", today = today).excerpts
        val text = prompt.answer("Τι είπε ο γιατρός;", excerpts).content
        assertTrue(text, "Μαρία: Ο γιατρός μού είπε" in text && "\nΕρώτηση: Τι είπε ο γιατρός;\n" in text && "5 Μαΐου 2026" in text)
    }

    @Test fun whoAsksWhoIsToHearAName() {
        val prompt = PromptBuilder("Γρηγόρης", today)
        fun said(vararg who: Pair<String, Long?>) = listOf(Excerpt(who.map { (name, person) -> MemoryLine(1, "Βράδυ", 0, 0, 1, name, person, "Εγώ δεν θα πιω.") }, 1.0))
        val voices = said("Μαρία" to 1L, "Φωνή Β" to null, "Φωνή Γ" to null)
        assertTrue("όπως «η Φωνή Β»." in prompt.answer("Ποιος δεν θα πιει;", voices).content)
        assertTrue("γράψε πώς τον λένε. " in prompt.answer("Με ποιον θα πάω;", said("Μαρία" to 1L)).content)
        assertTrue("πώς τον λένε" in prompt.answer("Και με ποιον;", voices, "Πότε είναι το ραντεβού;").content)
        assertFalse("πώς τον λένε" in prompt.answer("Και πότε φεύγουμε;", voices, "Ποιος θα οδηγήσει;").content)
        assertFalse("πώς τον λένε" in prompt.answer("Τι θα πιούμε;", voices).content)
    }
}

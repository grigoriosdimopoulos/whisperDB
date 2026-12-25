package com.whisperlm.app

import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Person
import com.whisperlm.app.domain.Speaker
import com.whisperlm.app.memory.MemoryLine
import com.whisperlm.app.ui.screens.people.Bond
import com.whisperlm.app.ui.screens.people.PeopleModel
import com.whisperlm.app.ui.screens.self.Statistics
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeopleTest {
    private val today = LocalDate.of(2026, 5, 14)

    private fun dialogue(id: Long, daysAgo: Long, minutes: Long, vararg people: Long?) = Dialogue(
        id, "", null, today.minusDays(daysAgo).atTime(20, 15).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), minutes * 60_000, "el", DialogueState.Ready, emptyList(),
        people.mapIndexed { i, person -> Speaker(i, person) },
    )

    private val dialogues = listOf(dialogue(1, 0, 30, 1, 2, null), dialogue(2, 0, 10, 2, 1), dialogue(3, 27, 5, 1, 3), dialogue(4, 28, 90, 4, null))

    @Test fun peopleHeardTogetherAreBound() {
        val bonds = PeopleModel.bonds(dialogues)
        assertEquals(Bond(1, 2, 2), bonds.first())
        assertEquals(setOf(Bond(1, 2, 2), Bond(1, 3, 1)), bonds.toSet())
        assertEquals(2, PeopleModel.unknown(dialogues))
    }

    @Test fun oneselfComesFirstThenThoseHeardMost() {
        val people = listOf(Person(1, "Α", dialogueCount = 1), Person(2, "Β", dialogueCount = 5), Person(3, "Γ", isSelf = true), Person(4, "Δ", dialogueCount = 1, speechMs = 9))
        assertEquals(listOf(3L, 2L, 4L, 1L), PeopleModel.order(people).map { it.id })
    }

    @Test fun countsWhatIsRemembered() {
        val lines = listOf(MemoryLine(1, "", 0, 0, 0, "", null, "δύο λέξεις"), MemoryLine(1, "", 0, 0, 0, "", null, "μία"))
        val statistics = Statistics.of(dialogues, lines, listOf(Person(1, "Α", isSelf = true), Person(2, "Β")), today)
        assertEquals(4, statistics.dialogues)
        assertEquals(1, statistics.people)
        assertEquals(3L, statistics.words)
        assertEquals(135 * 60_000L, statistics.heardMs)
        assertEquals(Statistics.DAYS, statistics.days.size)
        assertEquals(40 * 60_000L, statistics.days.last())
        // The oldest day that is shown; the one before it is not.
        assertEquals(5 * 60_000L, statistics.days.first())
        assertEquals(1f, statistics.heights.last())
        assertTrue(statistics.heights.first() in 0.18f..0.5f)
        assertEquals(0f, statistics.heights[5])
    }

    @Test fun nothingRememberedIsNoError() = assertTrue(Statistics().heights.all { it == 0f })
}

package com.whisperlm.app

import com.whisperlm.app.core.text.Numbers
import com.whisperlm.app.core.text.Phonetics
import com.whisperlm.app.core.text.StopWords
import com.whisperlm.app.ml.llm.ThinkFilter
import com.whisperlm.app.ml.llm.Tuning
import com.whisperlm.app.ml.whisper.Hallucinations
import com.whisperlm.app.ml.whisper.TranscriptSegment
import com.whisperlm.app.ml.whisper.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextTest {
    private fun same(vararg words: String) = assertEquals(words.toList().toString(), 1, words.map(Phonetics::sound).toSet().size)
    private fun sameStem(vararg words: String) =
        assertEquals(words.associateWith(Phonetics::stem).toString(), 1, words.map(Phonetics::stem).toSet().size)

    @Test fun wordsThatSoundAlikeHaveTheSameKey() {
        same("διοίκηση", "διήκηση", "διοικήσει", "ΔΙΟΙΚΗΣΗ")
        same("Παρασκευή", "παρασκευη", "ΠΑΡΑΣΚΕΥΗ", "παρασκεβί", "paraskevi", "paraskeyi")
        same("αυτοκίνητο", "αφτοκινιτο", "aytokinito", "aftokinito")
        same("ευχαριστώ", "εφχαριστό")
        same("γιατρός", "γιατρος")
        same("άλλος", "άλος")
        same("Ευαγγελία", "Εβαγγελία", "Εβαγκελία")
    }

    @Test fun vowelsThatAreSpokenApartStayApart() {
        assertNotEquals(Phonetics.sound("μαϊμού"), Phonetics.sound("μεμού"))
        assertEquals("maimu", Phonetics.sound("μαϊμού"))
        assertEquals("tsai", Phonetics.sound("τσάι"))
        assertEquals("ke", Phonetics.sound("και"))
    }

    @Test fun inflectionDisappearsInTheStem() {
        sameStem("γιατρός", "γιατρού", "γιατρό", "γιατροί", "γιατρούς", "γιατρών")
        sameStem("δουλειά", "δουλειές", "δουλειάς")
        sameStem("Γιώργος", "Γιώργου", "Γιώργο")
        sameStem("Μαρία", "Μαρίας", "Μαρια")
        sameStem("ραντεβού", "ραντεβου")
        sameStem("σπίτι", "σπιτιού", "σπίτια")
        assertNotEquals(Phonetics.stem("δουλειά"), Phonetics.stem("γιατρός"))
    }

    @Test fun stopWordsAreFoundWithoutAccents() {
        for (word in listOf("τι", "Τί", "ειναι", "Είναι", "στον", "για", "the", "what")) assertTrue(word, word in StopWords)
        for (word in listOf("γιατρός", "αυτοκίνητο", "Μαρία", "δουλειά", "money")) assertFalse(word, word in StopWords)
    }

    @Test fun numbersAreWrittenInDigits() {
        for ((said, written) in listOf(
            "Εγώ θα τους άλλαζα. Διακόσια ενενήντα ευρώ, όλα μαζί με την εργασία." to "Εγώ θα τους άλλαζα. 290 ευρώ, όλα μαζί με την εργασία.",
            "Μέχρι τις δεκαπέντε Ιανουαρίου το αργότερο" to "Μέχρι τις 15 Ιανουαρίου το αργότερο",
            "τέσσερις χιλιάδες διακόσια, το πολύ" to "4200, το πολύ",
            "Άσε το στα τέσσερις διακόσια." to "Άσε το στα 4200.",
            "χίλια λίτρα, χίλιες πεντακόσιες, δώδεκα χιλιάδες τριακόσια είκοσι ένα" to "1000 λίτρα, 1500, 12.321",
            "τρία εκατομμύρια διακόσιες χιλιάδες" to "3.200.000",
            "το δύο χιλιάδες είκοσι έξι" to "το 2026",
            "εκατόν σαράντα ευρώ τον μήνα, το τριάντα τοις εκατό" to "140 ευρώ τον μήνα, το 30%",
            "είκοσι, τρία και σαράντα πέντε" to "20, 3 και 45",
            "έντεκα διαμερίσματα από τα δεκαέξι" to "11 διαμερίσματα από τα 16",
            "να φέρει τρεις τέσσερις, σε δέκα δεκαπέντε λεπτά" to "να φέρει 3-4, σε 10-15 λεπτά",
            "έξι εννιά επτά δύο" to "6 9 7 2",
            "στις έξι είκοσι" to "στις 6 20",
            "ΕΊΚΟΣΙ ΤΡΊΑ" to "23",
        )) assertEquals(written, Numbers.inDigits(said))
        for (same in listOf("Ένα παιδί, μία φορά κι έναν καιρό", "χίλια δυο πράγματα", "Στις 8 Ιανουαρίου, 11:30", "εννιάμισι με δέκατο όροφο", "Hello, twenty two", "")) assertEquals(same, Numbers.inDigits(same))
    }

    @Test fun thinkingIsHiddenEvenWhenTheMarkersArriveInPieces() {
        val filter = ThinkFilter()
        val out = listOf("<th", "ink>\nΑς δω...", " <", "/thi", "nk>", "\n\nΤην ", "Παρασκευή", " < 5").joinToString("") { filter.push(it) } + filter.finish()
        assertEquals("Την Παρασκευή < 5", out)
    }

    @Test fun textWithoutThinkingPassesThrough() {
        val filter = ThinkFilter()
        assertEquals("a<b", "a<b".map { filter.push(it.toString()) }.joinToString("") + filter.finish())
    }

    @Test fun hallucinationsAreRecognised() {
        val segment = { text: String -> TranscriptSegment(0, 1000, listOf(Word(0, 1000, text))) }
        for (text in listOf("Υπότιτλοι AUTHORWAVE", " Thanks for watching!", "Σας ευχαριστώ που παρακολουθήσατε το βίντεο.", " ... ", "ναι ".repeat(20))) {
            assertTrue(text, Hallucinations.isLikely(segment(text)))
        }
        for (text in listOf("Ευχαριστώ πολύ, τα λέμε αύριο.", "Ναι, ναι, ναι, το ξέρω.", "Θα δω τους υπότιτλους της ταινίας.")) {
            assertFalse(text, Hallucinations.isLikely(segment(text)))
        }
    }

    @Test fun tuningSurvivesStorage() {
        val tuning = Tuning(123456789012, 4, 6, 88.5f, 21.25f, Tuning.GpuResult.Works, "Adreno (TM) 750 | v1", 300f, 18f)
        val read = Tuning.parse(tuning.serialize())!!
        assertEquals(tuning.copy(gpuName = "Adreno (TM) 750   v1"), read)
        assertTrue(read.gpuWins)
        assertEquals(null, Tuning.parse("nonsense"))
    }
}

package com.whisperlm.app.ui

import com.whisperlm.app.domain.ChatMessage
import com.whisperlm.app.domain.ChatRole
import com.whisperlm.app.domain.Dialogue
import com.whisperlm.app.domain.DialogueState
import com.whisperlm.app.domain.Line
import com.whisperlm.app.domain.Person
import com.whisperlm.app.domain.Source
import com.whisperlm.app.domain.Speaker
import com.whisperlm.app.domain.WordMark
import com.whisperlm.app.memory.MemoryLine
import com.whisperlm.app.ml.models.ModelFile
import com.whisperlm.app.ml.models.ModelKind
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/** A small life, for pictures and tests. */
internal object Sample {
    val people = listOf(
        Person(1, "Άννα", isSelf = true, dialogueCount = 6, sampleCount = 3, lastSeen = time(0, 11), speechMs = 1_900_000),
        Person(2, "Γιώργος", "αδερφός", 34, "Δουλεύει σε αρχιτεκτονικό γραφείο. Του αρέσουν τα μακαρόνια.", dialogueCount = 4, sampleCount = 4, lastSeen = time(0, 11), speechMs = 1_320_000),
        Person(3, "Μαρία", "συνάδελφος", dialogueCount = 3, sampleCount = 2, lastSeen = time(1, 18), speechMs = 780_000),
        Person(4, "Δρ. Παπαδοπούλου", "γιατρός", dialogueCount = 1, sampleCount = 1, lastSeen = time(5, 10), speechMs = 240_000),
        Person(5, "Νίκος", "φίλος", dialogueCount = 2, lastSeen = time(9, 21), speechMs = 560_000),
        Person(6, "Ελένη", "μητέρα", dialogueCount = 2, sampleCount = 1, lastSeen = time(2, 13), speechMs = 410_000),
    )

    private fun voice(index: Int, person: Int?, ms: Long) = people.firstOrNull { it.id == person?.toLong() }.let { Speaker(index, it?.id, it?.name, null, it?.isSelf == true, ms) }

    val dialogues = listOf(
        Dialogue(11, "Κυριακάτικο τραπέζι", "a.wav", time(0, 11), 1_504_000, "el", DialogueState.Ready, wave(1), listOf(voice(0, 1, 600_000), voice(1, 2, 500_000), voice(2, 6, 300_000))),
        Dialogue(12, "Συνομιλία 9:40", "b.wav", time(0, 9), 372_000, "el", DialogueState.Waiting, wave(2), emptyList()),
        Dialogue(13, "Συνάντηση για το έργο", "c.wav", time(1, 18), 2_815_000, "el", DialogueState.Ready, wave(3), listOf(voice(0, 3, 900_000), voice(1, 1, 800_000), voice(2, null, 400_000))),
        Dialogue(14, "Ραντεβού με τη γιατρό", "d.wav", time(5, 10), 902_000, "el", DialogueState.Ready, wave(4), listOf(voice(0, 4, 240_000), voice(1, 1, 200_000))),
        Dialogue(15, "Για το ταξίδι στη Νάξο", "e.wav", time(9, 21), 1_210_000, "el", DialogueState.Ready, wave(5), listOf(voice(0, 5, 560_000), voice(1, 1, 300_000))),
    )

    /** Every word is clear, except for some. */
    private fun marks(words: Int, vararg unclear: Int) = List(words) { WordMark(it * 350, if (it in unclear) 0.25f else 0.95f) }

    val lines = listOf(
        Line(101, 0, 1_200, 5_100, "Γιώργο, τελικά θα έρθετε το Σάββατο ή την Κυριακή;"),
        Line(102, 1, 5_600, 10_900, "Την Κυριακή, γιατί το Σάββατο έχω να παραδώσω τα σχέδια για το σπίτι στην Αίγινα.", marks(15, 14)),
        Line(103, 1, 11_200, 14_000, "Θα φέρω εγώ το κρασί, μη σε νοιάζει."),
        Line(104, 2, 14_600, 19_800, "Φέρτε και τα παιδιά. Έχω φτιάξει παστίτσιο για δέκα άτομα."),
        Line(105, 0, 20_300, 27_000, "Μαμά, θυμήσου ότι η Ιφιγένεια δεν τρώει γαλακτοκομικά. Μίλησα με τη γιατρό την περασμένη εβδομάδα.", marks(15, 4, 7)),
        Line(106, 2, 27_400, 33_000, "Το ξέρω, γι' αυτήν έχω κάνει γεμιστά. Θα στρώσω στην αυλή αν δεν βρέξει."),
        Line(107, 1, 33_600, 38_100, "Λέει ότι θα έχει ήλιο. Στις δύο το μεσημέρι είναι καλά;"),
        Line(108, 0, 38_500, 41_700, "Στις δύο, τέλεια. Ποιος θα πάρει τον παππού;"),
        Line(109, 1, 42_000, 45_400, "Θα περάσω εγώ στη μιάμιση από το σπίτι του."),
    )

    val memory = lines.map { l -> MemoryLine(11, "Κυριακάτικο τραπέζι", time(0, 11), l.startMs, l.endMs, dialogues[0].speakers[l.speaker].label, dialogues[0].speakers[l.speaker].personId, l.text) }

    val chat = listOf(
        ChatMessage(1, ChatRole.User, "Τι ώρα είπαμε για την Κυριακή;"),
        ChatMessage(
            2, ChatRole.Assistant, "Είπατε στις δύο το μεσημέρι, στην αυλή της Ελένης αν δεν βρέξει. Ο Γιώργος θα περάσει στη μιάμιση να πάρει τον παππού και θα φέρει το κρασί.",
            listOf(Source(11, 33_600, "Κυριακάτικο τραπέζι", time(0, 11)), Source(13, 0, "Συνάντηση για το έργο", time(1, 18))),
        ),
        ChatMessage(3, ChatRole.User, "Και τι δεν τρώει η Ιφιγένεια;"),
    )

    val models = listOf(
        ModelFile(ModelKind.Speech, sized("cohere-transcribe-2.0-Q4_K_M.gguf", 1_404_711_296), true, sharp = true),
        ModelFile(ModelKind.Chat, sized("gemma-3-1b-it-qat-Q4_0.gguf", 720_425_600), true),
        ModelFile(ModelKind.Chat, sized("gemma-4-E2B-it-qat-UD-Q4_K_XL.gguf", 2_620_370_976), false),
    )

    fun time(daysAgo: Long, hour: Int): Long = LocalDate.now().minusDays(daysAgo).atTime(hour, 12).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun wave(seed: Int): List<Float> {
        val random = Random(seed)
        return List(96) { i -> (0.15f + abs(sin(i * 0.31f * seed)) * random.nextFloat()).coerceIn(0.05f, 1f) }
    }

    /** A file that only has a name and a size. */
    fun sized(name: String, bytes: Long): File = object : File("/models/$name") {
        override fun length() = bytes
    }
}

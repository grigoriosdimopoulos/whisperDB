package com.whisperlm.app.memory

import com.whisperlm.app.domain.ChatMessage
import com.whisperlm.app.domain.ChatRole
import com.whisperlm.app.ml.llm.LlmMessage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Puts together what the model reads. The system message never changes between
 * questions, so the model keeps it in memory and only reads what is new.
 */
class PromptBuilder(private val userName: String?, private val today: LocalDate = LocalDate.now()) {

    val system: LlmMessage = LlmMessage(
        LlmMessage.SYSTEM,
        buildString {
            append("Είσαι η Μνημοσύνη, η μνήμη ")
            append(if (userName.isNullOrBlank()) "του χρήστη" else "του ανθρώπου που λέγεται $userName")
            append(". Απαντάς σε ερωτήσεις για συνομιλίες που έχουν ηχογραφηθεί.\n")
            append("Κανόνες:\n")
            append("- Χρησιμοποίησε μόνο όσα γράφουν τα αποσπάσματα. Μην επινοείς τίποτα.\n")
            append("- Αν η απάντηση δεν υπάρχει στα αποσπάσματα, πες: «Δεν το θυμάμαι από τις συνομιλίες μας».\n")
            append("- Απάντησε κατευθείαν και σύντομα, με μία έως τρεις προτάσεις, στη γλώσσα της ερώτησης.\n")
            append("- Μην αντιγράφεις ολόκληρα τα αποσπάσματα.\n")
            append("Σήμερα είναι ").append(DAY.format(today)).append('.')
        },
    )

    /**
     * @param excerpts already cut down to what fits
     * @param searched false when the question is not about any conversation
     */
    fun question(question: String, excerpts: List<Excerpt>, searched: Boolean): LlmMessage = LlmMessage(
        LlmMessage.USER,
        buildString {
            if (excerpts.isNotEmpty()) {
                append("Αποσπάσματα από τις συνομιλίες:\n\n")
                excerpts.forEach { append(excerpt(it)).append('\n') }
                append("Ερώτηση: ").append(question.trim())
            } else if (searched) {
                append("Δεν βρέθηκε κανένα απόσπασμα για αυτή την ερώτηση.\n\nΕρώτηση: ").append(question.trim())
            } else {
                append(question.trim())
            }
        },
    )

    fun excerpt(excerpt: Excerpt): String = buildString {
        append("«").append(excerpt.title).append("», ").append(date(excerpt.recordedAt)).append(":\n")
        var speaker: String? = null
        for (line in excerpt.lines) {
            if (line.speakerName != speaker) {
                if (speaker != null) append('\n')
                append(line.speakerName).append(": ")
                speaker = line.speakerName
            } else {
                append(' ')
            }
            append(line.text)
        }
        append('\n')
    }

    /** The last exchanges, newest kept first when space runs out. */
    fun history(messages: List<ChatMessage>, maxChars: Int): List<LlmMessage> {
        val out = ArrayDeque<LlmMessage>()
        var left = maxChars
        for (message in messages.asReversed()) {
            val text = message.text.trim()
            if (text.isEmpty()) continue
            if (text.length > left) break
            left -= text.length
            out.addFirst(LlmMessage(if (message.role == ChatRole.User) LlmMessage.USER else LlmMessage.ASSISTANT, text))
        }
        // Chat templates insist on starting with the user and taking turns.
        while (out.firstOrNull()?.role == LlmMessage.ASSISTANT) out.removeFirst()
        val clean = ArrayList<LlmMessage>()
        for (message in out) {
            if (clean.lastOrNull()?.role == message.role) clean.removeAt(clean.lastIndex)
            clean += message
        }
        if (clean.lastOrNull()?.role == LlmMessage.USER) clean.removeAt(clean.lastIndex)
        return clean
    }

    private fun date(epochMs: Long): String {
        val time = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
        val day = time.toLocalDate()
        val prefix = when (day) {
            today -> "σήμερα, "
            today.minusDays(1) -> "χθες, "
            else -> ""
        }
        return prefix + DAY.format(day) + TIME.format(time)
    }

    private companion object {
        val GREEK: Locale = Locale.forLanguageTag("el")
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", GREEK)
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern(" 'στις' HH:mm", GREEK)
    }
}

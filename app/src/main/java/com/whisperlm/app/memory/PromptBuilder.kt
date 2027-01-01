package com.whisperlm.app.memory

import com.whisperlm.app.core.text.Numbers
import com.whisperlm.app.core.text.Phonetics
import com.whisperlm.app.domain.ChatMessage
import com.whisperlm.app.domain.ChatRole
import com.whisperlm.app.ml.llm.LlmMessage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Puts together what the model reads. The system message never changes between
 * questions, so the model keeps it in memory and only reads what is new.
 *
 * What to do stands at the very end, after the conversations: a small model
 * forgets what it was told at the beginning. And only a question that can go
 * unanswered comes with the words for that. Told that it may say «Δεν το θυμάμαι»,
 * a small model says so to «τι είπαμε σήμερα;» as well.
 */
class PromptBuilder(private val userName: String?, private val today: LocalDate = LocalDate.now()) {

    val system: LlmMessage = LlmMessage(
        LlmMessage.SYSTEM,
        buildString {
            append("Είσαι η Μνημοσύνη, η μνήμη ")
            append(if (userName.isNullOrBlank()) "του χρήστη" else "του ανθρώπου που λέγεται $userName")
            append(". Ξέρεις όσα ειπώθηκαν σε συνομιλίες του που ηχογραφήθηκαν, και απαντάς σε ερωτήσεις για αυτές.\n")
            append("- Γράψε απλά, σωστά και σύντομα, στη γλώσσα της ερώτησης.\n")
            append("- Μην επινοείς ονόματα, αριθμούς ή γεγονότα.\n")
            append("- Τα λόγια γράφτηκαν αυτόματα από ήχο. Αν μια λέξη δεν ταιριάζει, βρες το νόημα από τις υπόλοιπες.\n")
            append("Σήμερα είναι ").append(DAY.format(today)).append('.')
        },
    )

    /** For what has nothing to do with the memory. Whoever is told to be the memory of somebody else knows no recipes. */
    private val helper = LlmMessage(
        LlmMessage.SYSTEM,
        "Είσαι η Μνημοσύνη, μια βοηθός που ξέρει πολλά και γράφει απλά, σωστά και σύντομα ελληνικά. Βοηθάς πρόθυμα σε ό,τι σου ζητάνε.\nΣήμερα είναι ${DAY.format(today)}.",
    )

    /** The lines as the model reads them. The same ones are measured again and again, until it is clear how many fit. */
    private val written = ConcurrentHashMap<String, String>()

    /**
     * A question about something that was said, or one that goes on from the one [before] it. The [excerpts] are already cut
     * down to what fits. Where there are [answers] to it, the question is which of them is right, here as in those below:
     * a small model can tell that, but when it was to write a better one from all of them, it spoiled some that were right.
     */
    fun answer(question: String, excerpts: List<Excerpt>, before: String? = null, answers: List<String> = emptyList()) = user {
        append("Αποσπάσματα από τις συνομιλίες:\n\n")
        excerpts.forEach { append(excerpt(it)).append('\n') }
        // «Ποιος θα οδηγάει; Και πότε φεύγουμε;»: with both in one line, a small model often answered only the first.
        if (before != null) append("Πριν ρώτησα: «").append(before.trim()).append("»\n")
        append("Ερώτηση: ").append(question.trim()).append('\n')
        if (answers.isNotEmpty()) return@user which("Απάντηση", answers, "τα αποσπάσματα", "σωστή")
        append("Απάντησε μόνο από τα αποσπάσματα, κατευθείαν, με μία έως τρεις προτάσεις.")
        // «Ποιος δεν θα πιει;» was answered with what somebody had said: «Εγώ δεν θα πιω».
        if (Phonetics.words(question).any { Phonetics.plain(it) in WHO }) {
            append(" Όταν κάποιος λέει «εγώ», γράψε πώς τον λένε")
            excerpts.firstNotNullOfOrNull { excerpt -> excerpt.lines.firstOrNull { it.personId == null } }?.let { append(", όπως «η ").append(it.speakerName).append('»') }
            append('.')
        }
        append(" Αν δεν λένε τίποτα για αυτό, γράψε μόνο: «").append(IGNORANCE).append(".»")
    }

    /** A question about several conversations at once: a day, a person, or everything that was said lately. */
    fun overview(question: String, excerpts: List<Excerpt>, answers: List<String> = emptyList()) = user {
        append("Συνομιλίες, από την πιο παλιά ως την πιο πρόσφατη:\n\n")
        excerpts.forEach { append(excerpt(it)).append('\n') }
        append("Ερώτηση: ").append(question.trim()).append('\n')
        if (answers.isNotEmpty()) return@user which("Απάντηση", answers, "τις συνομιλίες", "η πιο σωστή και λέει τα πιο πολλά")
        append("Απάντησε με δικά σου λόγια, χωρίς να αντιγράφεις τους διαλόγους. Για κάθε συνομιλία γράψε μία γραμμή που αρχίζει με «- » και λέει σε μία ή δύο προτάσεις τι συζητήθηκε και τι αποφασίστηκε.")
    }

    /** What a conversation was about that is short enough to be read, or passages from its whole length. */
    fun summary(question: String, excerpts: List<Excerpt>, answers: List<String> = emptyList()) = user {
        append(if (excerpts.size > 1) "Αποσπάσματα από μια συνομιλία, με τη σειρά:\n\n" else "Μια συνομιλία:\n\n")
        excerpts.forEach { append(excerpt(it)).append('\n') }
        if (answers.isNotEmpty()) return@user which("Σύνοψη", answers, "τη συνομιλία", "η πιο σωστή και λέει τα πιο πολλά")
        append(question.trim()).append('\n').append(HOW_TO_SUM_UP)
    }

    private fun StringBuilder.which(name: String, answers: List<String>, read: String, right: String) {
        // Short ones each in a line, longer ones with some space between them.
        val long = answers.any { '\n' in it.trim() }
        answers.forEachIndexed { i, text -> append(name).append(' ').append(i + 1).append(if (long) ":\n" else ": ").append(text.trim()).append(if (long) "\n\n" else "\n") }
        append("Διάβασε ξανά ").append(read).append(". Ποια ").append(name.lowercase()).append(" είναι ").append(right)
        // Asked only for a number, it wrote 85 where the right answer was «85 ευρώ».
        append("; Γράψε μόνο «").append(name).append("» και τον αριθμό της.")
    }

    /** One [part] of a conversation that is too long to be read at once, in so many [points]. */
    fun part(part: Excerpt, number: Int, of: Int, points: Int, answers: List<String> = emptyList()) = user {
        append("Το μέρος ").append(number).append(" από τα ").append(of).append(" μιας μεγάλης συνομιλίας:\n\n").append(excerpt(part))
        append('\n')
        if (answers.isNotEmpty()) return@user which("Σύνοψη", answers, "αυτό το μέρος", "η πιο σωστή και λέει τα πιο πολλά")
        append("Γράψε τα πιο σημαντικά από αυτό το μέρος, το πολύ ").append(NUMBERS[points] ?: points.toString())
        append(" σύντομες γραμμές που αρχίζουν με «- »: τι συζητήθηκε, τι αποφασίστηκε, τι πρέπει να γίνει, και τα ποσά, τις ώρες και τις ημερομηνίες που ειπώθηκαν.")
        append(WHO_DOES_WHAT)
    }

    /**
     * Nothing was found. That may be because it was never said, or because it is something that everybody knows. The [helper]
     * can tell which: the memory of somebody would only say that it does not remember the capital of Italy.
     */
    fun nothing(question: String): List<LlmMessage> = listOf(
        helper,
        user {
            append(question.trim())
            append("\n(Αν ρωτάω για τη δική μου ζωή ή για κάτι που μόνο εγώ και οι δικοί μου ξέρουμε, γράψε μόνο: «").append(IGNORANCE).append(".»)")
        },
    )

    /** Something that can be done without the memory. */
    fun help(question: String): List<LlmMessage> = listOf(helper, chat(question))

    /** «Γεια σου»: nothing to look for. */
    fun chat(question: String) = user { append(question.trim()) }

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
            append(written.getOrPut(line.text) { Numbers.inDigits(line.text) })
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

    private inline fun user(write: StringBuilder.() -> Unit) = LlmMessage(LlmMessage.USER, buildString(write))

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

    companion object {
        private val NAMED = Regex("(?:Απάντηση|Σύνοψη)\\W*(\\d)(?!\\d)", RegexOption.IGNORE_CASE)
        private val ONLY_A_NUMBER = Regex("\\W*(\\d)\\W*")

        /** Which one was chosen, from 0, or null when that is not clear. */
        fun chosen(said: String): Int? = (NAMED.find(said) ?: ONLY_A_NUMBER.matchEntire(said))?.groupValues?.get(1)?.toInt()?.minus(1)

        /** What the model is to write when it has found no answer. */
        const val IGNORANCE = "Δεν το θυμάμαι από τις συνομιλίες μας"

        /** The same in the words that models choose themselves: «Δεν αναφέρεται πότε θα πάμε». «Δεν έχει γκαράζ» is an answer. */
        private val IGNORANT = Regex(
            "\\P{L}*(δεν (το |σε |τη |τον )?(θυμάμαι|αναφέρ|γνωρίζ|ξέρω |προκύπτ|διευκρινίζ|βρήκα|βρίσκω|γίνεται (καμία )?αναφορά|λένε τίποτα|λέει τίποτα|" +
                "(υπάρχ(ει|ουν)|έχω|δίνονται|δίνεται) (\\p{L}+ )?(πληροφορ|αναφορ|στοιχεί|πρόσβαση))|(στα |τα |από τα )αποσπάσματα (\\p{L}+ ){0,4}?δεν )",
            RegexOption.IGNORE_CASE,
        )

        /** Longer than this it says more than that. */
        private const val SHORT = 160

        fun admitsIgnorance(text: String) = text.length < SHORT && IGNORANT.matchesAt(text, 0)

        /** Whether an answer that is still being written may become one like that. */
        fun mayAdmitIgnorance(text: String): Boolean = text.length < SHORT && IGNORANT.toPattern().matcher(text).let { it.lookingAt() || it.hitEnd() }

        /** An answer that had to end in the middle of the last point of a list, without that. */
        fun withoutHalfALine(text: String): String {
            val last = text.trimEnd().substringAfterLast('\n').trimStart()
            val inAList = last.startsWith("- ") || last.startsWith("* ") || last.startsWith("• ")
            return if (inAList && '\n' in text.trimEnd() && last.last() !in ".;!") text.trimEnd().substringBeforeLast('\n').trimEnd() else text
        }

        private val WHO = "ποιος ποια ποιον ποιοι ποιους ποιες ποιανού τίνος who whom whose".split(' ').mapTo(HashSet(), Phonetics::plain)

        private val NUMBERS = mapOf(2 to "δύο", 3 to "τρεις", 4 to "τέσσερις", 5 to "πέντε")

        /**
         * Asked who does what, a small model gives everybody something to do: words of «Φωνή Γ» go to somebody whose name was only
         * mentioned, and what one of them is told to do is done by the one who said so. An example helps more than any rule.
         */
        private const val WHO_DOES_WHAT = " Μη γράφεις ποιος θα κάνει κάτι, αν δεν είναι σίγουρο. Παράδειγμα: αν λένε «Φωνή Χ: Πότε θα το πάρω; Φωνή Ψ: Αύριο. " +
            "Θα σου το φέρω εγώ, γιατί ο Πάνος λείπει.», γράφεις «- Η Φωνή Χ θα το πάρει αύριο. - Θα το φέρει η Φωνή Ψ, γιατί ο Πάνος λείπει.»"

        private const val HOW_TO_SUM_UP = "Ξεκίνα με μία πρόταση που λέει τι συζήτησαν. Μετά γράψε τα πιο σημαντικά, το πολύ έξι, το καθένα σε δική του γραμμή που αρχίζει με «- »: " +
            "τι αποφασίστηκε, τι πρέπει να γίνει, και τα ποσά, τις ώρες και τις ημερομηνίες που ειπώθηκαν." + WHO_DOES_WHAT

        private val GREEK: Locale = Locale.forLanguageTag("el")
        private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", GREEK)
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern(" 'στις' HH:mm", GREEK)
    }
}

package com.whisperlm.app.domain

import com.whisperlm.app.core.text.Phonetics

/**
 * What a hearing model made of the recording that comes with the app: three Greek sentences whose words are known,
 * read out, and placed by computation in a room three metres from the microphone. It takes seconds, and shows
 * whether the model works on this phone at all, before somebody waits for an hour of conversation.
 *
 * @param right how many of the words it wrote, in their order, and [written] how many words it wrote altogether
 */
data class Trial(val right: Int = 0, val written: Int = 0, val end: End = End.Done) {
    enum class End {
        /** It listened to the end. */
        Done,

        /** Its file cannot be read: a part of it is missing, or it is not what it seemed to be. */
        Unreadable,

        /** It broke off, or its numbers were no numbers any more. */
        Broken,

        /** The app came to a bad end with it. As a rule the memory of the phone was not enough. */
        Fatal,

        /** It had not come to the end of twenty seconds of sound when minutes had passed, and was stopped. */
        Slow,
    }

    /** This phone is not enough for it. Asking it once more would cost as much again, so nobody does that unasked. */
    val tooMuch: Boolean get() = end == End.Fatal || end == End.Slow

    /**
     * Something is broken, the file or the way it is computed here. The [sharp] models know Greek well and write
     * nearly all of the words when they work. A small Whisper that writes a few may simply be weak.
     */
    fun failed(sharp: Boolean): Boolean = end != End.Done || sharp && right * 3 < WORDS

    fun encoded(): String = "$right $written ${end.name}"

    companion object {
        /** What is said in assets/trial/greek.wav. */
        const val TEXT = "Επομένως, το μολύβι όταν εμφανίστηκε έγινε ένας καλός φίλος για πολλούς. " +
            "Ο κόσμος πλέον γράφει μηνύματα σε οθόνες υπολογιστών, χωρίς να χρειάζεται ποτέ να πιάσει ξύστρα. " +
            "Κάποιος μπορεί να αναρωτηθεί τι θα απογίνει το πληκτρολόγιο όταν εμφανιστεί κάτι νεότερο."

        private val words = wordsOf(TEXT)
        val WORDS = words.size

        /** How many of them the two Cohere models write on a computer, with the engine of this app: what a phone that computes as it should comes to as well. */
        const val LARGE_WRITES = 38
        const val NANO_WRITES = 36

        /** Counts the words of the recording in what a model wrote. Accents and capitals do not matter. */
        fun of(text: String): Trial {
            val written = wordsOf(text)
            // The longest row of words that both have in the same order.
            var before = IntArray(written.size + 1)
            for (word in words) {
                val now = IntArray(written.size + 1)
                for (i in written.indices) now[i + 1] = if (written[i] == word) before[i] + 1 else maxOf(before[i + 1], now[i])
                before = now
            }
            return Trial(before.last(), written.size)
        }

        fun decode(text: String): Trial? {
            val parts = text.split(' ')
            if (parts.size != 3) return null
            return Trial(parts[0].toIntOrNull() ?: return null, parts[1].toIntOrNull() ?: return null, End.entries.firstOrNull { it.name == parts[2] } ?: return null)
        }

        private fun wordsOf(text: String): List<String> = Phonetics.words(Phonetics.plain(text))
    }
}

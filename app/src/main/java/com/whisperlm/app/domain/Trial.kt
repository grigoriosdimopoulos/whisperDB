package com.whisperlm.app.domain

import com.whisperlm.app.core.text.Phonetics

/**
 * What a hearing model made of the recording that comes with the app: three Greek sentences whose words are known,
 * read out, and placed by computation in a room three metres from the microphone. It takes seconds, and shows
 * whether the model works on this phone at all, before somebody waits for an hour of conversation.
 *
 * @param right how many of the words it wrote, in their order, and [written] how many words it wrote altogether
 * @param light whether it listened in the light way, which asks little of the memory of the phone and lets other parts of
 *   the engine do the work; null where a version of the app has noted this that knew only the usual way, and never
 *   looked at the file
 * @param pieces of how many pieces of its file it is known how they should be, 0 for a file that the app does not know;
 *   and how many of them are [hurt]
 */
data class Trial(val right: Int = 0, val written: Int = 0, val end: End = End.Done, val light: Boolean? = false, val pieces: Int = 0, val hurt: Int = 0) {
    enum class End {
        /** It listened to the end. */
        Done,

        /** Its file cannot be read: a part of it is missing, or it is not what it seemed to be. */
        Unreadable,

        /** Its file is written for another program or another version of this one. The same file once more would be no better. */
        Foreign,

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

    /**
     * Whether the light way is the one to go on with. Only the [sharp] models have two. It is when it has worked, when the
     * usual one was too much for the phone, and when nothing but the usual one has failed, although the file is right as
     * far as is known.
     */
    fun goesLight(sharp: Boolean): Boolean = sharp && (tooMuch || when (light) {
        true -> !failed(sharp = true)
        false -> failed(sharp = true) && hurt == 0
        null -> false
    })

    /**
     * Whether one that has failed may work all the same: its file is not to blame as far as is known, and not every way was
     * tried. One that has a single way gets another chance only where nobody has looked at its file yet.
     */
    fun mayYetWork(sharp: Boolean): Boolean =
        failed(sharp) && hurt == 0 && end != End.Foreign && if (sharp) light != true else light == null && !tooMuch

    fun encoded(): String = "$right $written ${end.name}" + if (light == null) "" else " ${if (light) LIGHT else USUAL} $pieces $hurt"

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

        private const val LIGHT = "Light"
        private const val USUAL = "Usual"

        fun decode(text: String): Trial? {
            val parts = text.split(' ')
            if (parts.size != 3 && parts.size != 6) return null
            val short = Trial(parts[0].toIntOrNull() ?: return null, parts[1].toIntOrNull() ?: return null, End.entries.firstOrNull { it.name == parts[2] } ?: return null, light = null)
            if (parts.size == 3) return short
            val light = when (parts[3]) { LIGHT -> true; USUAL -> false; else -> return null }
            return short.copy(light = light, pieces = parts[4].toIntOrNull() ?: return null, hurt = parts[5].toIntOrNull() ?: return null)
        }

        private fun wordsOf(text: String): List<String> = Phonetics.words(Phonetics.plain(text))
    }
}

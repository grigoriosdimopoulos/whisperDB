package com.whisperlm.app.ui.screens.dialogue

import com.whisperlm.app.domain.Heard
import com.whisperlm.app.ui.components.Format

/**
 * What there is to say about a conversation out of which no words came: what was done
 * with its sound, as it is. [detail] holds the numbers, for whoever wants to know why.
 */
class NoWords(val title: String, val body: String, val detail: String? = null) {
    companion object {
        /** Where to find an ear that is given all of a recording. */
        private const val SHARP = "Το Cohere Transcribe, στο Εργαστήριον,"

        /**
         * @param sharpEar the model that listened is given all of a recording, not only where the voice detector hears somebody
         * @param sharpKnows such a model knows the language that is spoken here, so it is worth pointing to
         */
        fun about(heard: Heard?, sharpEar: Boolean, sharpKnows: Boolean = true): NoWords = when {
            heard == null -> NoWords("Δεν ξεχώρισα λόγια", "Δεν βρήκα λόγια σε αυτή την ηχογράφηση.")
            heard.words > 0 -> NoWords("Δεν έχει μείνει κείμενο", "Οι γραμμές αυτής της συνομιλίας έχουν σβηστεί. Ο ήχος είναι ακόμη εδώ.")
            heard.mute -> NoWords(
                "Η ηχογράφηση δεν έχει ήχο",
                "Από την αρχή ως το τέλος της δεν ακούγεται τίποτα, ούτε θόρυβος. Το μικρόφωνο ήταν κλειστό ή το αρχείο είναι άδειο.",
            )
            heard.spoken -> NoWords(
                "Το μοντέλο δεν έγραψε τίποτα",
                "Ο ανιχνευτής άκουσε φωνές σε ${Format.time(heard.voiceMs)} από τα ${Format.time(heard.totalMs)}, καθαρά πάνω από τον θόρυβο, " +
                    "κι όμως το μοντέλο ακοής δεν έγραψε ούτε λέξη. Αν δεν είναι μουσική ή τραγούδι, δοκίμασε άλλο μοντέλο: " +
                    "στο Εργαστήριον θα βρεις κι άλλα, και η «Δοκιμή» εκεί δείχνει ποια δουλεύουν σε αυτό το κινητό.",
                numbers(heard),
            )
            sharpEar -> NoWords(
                "Δεν ξεχώρισα λόγια",
                when {
                    // A good part of it is a microphone that was shut off, and that is the first thing to know about it.
                    heard.whole && heard.silentMs * 5 >= heard.totalMs ->
                        "Σε ${Format.time(heard.silentMs)} από τα ${Format.time(heard.totalMs)} δεν υπάρχει καθόλου ήχος, σαν να ήταν κλειστό το μικρόφωνο. " +
                            "Άκουσα τα υπόλοιπα και δεν βρήκα λόγια που να μπορώ να γράψω."
                    heard.whole -> "Άκουσα ολόκληρη την ηχογράφηση και δεν βρήκα λόγια που να μπορώ να γράψω. ${why(heard)}"
                    else -> "Άκουσα ${Format.time(heard.listenedMs)} από τα ${Format.time(heard.totalMs)} και δεν βρήκα λόγια που να μπορώ να γράψω. ${why(heard)}"
                },
                numbers(heard),
            )
            // The detector did hear voices, with help, and the engine kept most of them from Whisper: it
            // was not sure of them, or they do not stand clear of the noise next to them. See stt.cpp.
            heard.voiceMs >= 2_000 && heard.listenedMs * 2 < heard.voiceMs -> NoWords("Δεν ξεχώρισα λόγια", withheld(heard, sharpKnows), numbers(heard))
            heard.listenedMs < 1_000 -> NoWords(
                "Δεν ξεχώρισα λόγια",
                "Ο ανιχνευτής φωνής δεν άκουσε κανέναν να μιλάει, και το Whisper γράφει μόνο εκεί όπου εκείνος ακούει φωνή. " +
                    "Μέσα σε θόρυβο ή από μακριά συχνά δεν ακούει." + if (sharpKnows) " $SHARP ακούει ολόκληρη την ηχογράφηση." else "",
                numbers(heard),
            )
            else -> NoWords(
                "Δεν ξεχώρισα λόγια",
                "Έδωσα στο Whisper τα σημεία όπου ο ανιχνευτής άκουσε φωνή, ${Format.time(heard.listenedMs)} συνολικά, και δεν έγραψε λόγια." +
                    if (sharpKnows) " $SHARP ακούει καλύτερα μέσα σε θόρυβο και από μακριά." else "",
                numbers(heard),
            )
        }

        /** Why Whisper was given so little of what the detector heard, and what it made of that. */
        private fun withheld(heard: Heard, sharpKnows: Boolean): String {
            val sound = if (heard.noisy) {
                "Ο θόρυβος εδώ είναι σχεδόν όσο δυνατός όσο οι φωνές. Μέσα σε τέτοιο θόρυβο"
            } else {
                "Ο ανιχνευτής φωνής άκουσε κάτι σαν φωνή σε ${Format.time(heard.voiceMs)} από τα ${Format.time(heard.totalMs)}, όχι όμως " +
                    "καθαρά πάνω από τον θόρυβο. Σε τέτοιο ήχο"
            }
            val given = if (heard.listenedMs < 1_000) {
                "και εδώ δεν άκουσε τίποτα καθαρά."
            } else {
                "εδώ ${Format.time(heard.listenedMs)}, και σε αυτά δεν έγραψε λόγια."
            }
            val sharp = if (sharpKnows) " $SHARP ακούει ολόκληρη την ηχογράφηση." else ""
            return "$sound το Whisper επινοεί κείμενο, γι' αυτό του δίνω μόνο όσα ο ανιχνευτής φωνής ακούει καθαρά, $given$sharp"
        }

        /** The likeliest reason, as far as the engine can tell. */
        private fun why(heard: Heard) =
            if (heard.noisy) "Ο θόρυβος εδώ είναι σχεδόν όσο δυνατός όσο οι φωνές." else "Αν κάποιος μιλάει, η φωνή είναι πολύ σιγανή ή σκεπασμένη από θόρυβο."

        private fun numbers(heard: Heard): String = listOfNotNull(
            "Διάρκεια ${Format.time(heard.totalMs)}",
            "στο μοντέλο ${Format.time(heard.listenedMs)} σε ${Format.count(heard.pieces, "κομμάτι", "κομμάτια")}",
            "ανιχνευτής φωνής ${Format.time(heard.voiceMs)}",
            "χωρίς ήχο ${Format.time(heard.silentMs)}".takeIf { heard.silentMs >= 1_000 },
            "στάθμη ${heard.quietDb} dB" + if (heard.voiceDb != 0) ", φωνές ${heard.voiceDb} dB" else "",
            "δεύτερη ακρόαση".takeIf { heard.twice },
            // Rounded up: a look that took less than a second took some time all the same.
            "χρόνος ακρόασης ${Format.time(heard.wordsMs + 999)}".takeIf { heard.wordsMs > 0 },
        ).joinToString(" · ")
    }
}

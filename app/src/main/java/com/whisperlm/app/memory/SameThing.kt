package com.whisperlm.app.memory

import com.whisperlm.app.core.text.Phonetics

/**
 * Everyday words that people use for the same thing: whoever asks about the «αυτοκίνητο» finds the «αμάξι» too.
 *
 * Only words that really take each other's place when people talk. A question in altogether other words is found by reading
 * what was said last, see [Recall.latest].
 */
internal object SameThing {
    /** None of these may sound like a name or an everyday verb without its ending: «φέρι» would find every «φέρε». */
    private val GROUPS = listOf(
        "αυτοκίνητο αμάξι", "μηχανή μηχανάκι μοτοσικλέτα", "αεροπλάνο πτήση", "πλοίο καράβι", "ταξίδι εκδρομή διακοπές",
        "γιατρός ιατρός", "νοσοκομείο κλινική", "φάρμακο χάπι", "άρρωστος ασθένεια", "οδοντίατρος δόντι",
        "χρήματα λεφτά ευρώ", "τιμή κοστίζει στοιχίζει ευρώ", "πληρώνω πληρώσω πληρωμή", "αγοράσουμε ψωνίσουμε",
        "δουλειά εργασία", "αφεντικό διευθυντής προϊστάμενος", "ραντεβού συνάντηση",
        "σπίτι διαμέρισμα", "νοίκι ενοίκιο", "ρεύμα ΔΕΗ", "θέρμανση καλοριφέρ πετρέλαιο", "μετακόμιση μετακομίζω",
        "μάστορας τεχνικός υδραυλικός", "μάστορας τεχνικός ηλεκτρολόγος", "οικόπεδο χωράφι κτήμα",
        "μαμά μητέρα μάνα", "μπαμπάς πατέρας", "αδερφός αδελφός", "παιδί γιος", "παιδί κόρη", "άντρας σύζυγος", "γυναίκα σύζυγος",
        "διαζύγιο χωρισμός χωρίζουν", "καβγάς τσακωμός τσακώθηκαν τσακωθήκαμε", "κηδεία θάνατος πέθανε",
        "φαγητό φαΐ γεύμα", "εστιατόριο ταβέρνα", "μαγαζί κατάστημα", "πανεπιστήμιο σχολή",
        "κινητό τηλέφωνο", "υπολογιστής κομπιούτερ λάπτοπ",
    )

    private val others: Map<String, Set<String>> = HashMap<String, MutableSet<String>>().apply {
        for (group in GROUPS) {
            val stems = group.split(' ').map(Phonetics::stem)
            for (stem in stems) getOrPut(stem) { LinkedHashSet() } += stems - stem
        }
    }

    /** The stems of the other words for what the word with this [stem] means. */
    fun meantBy(stem: String): Set<String> = others[stem].orEmpty()
}

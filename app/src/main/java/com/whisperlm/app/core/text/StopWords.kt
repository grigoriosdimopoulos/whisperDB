package com.whisperlm.app.core.text

/** Words that say nothing about the subject of a question. */
object StopWords {
    private const val GREEK =
        "ο η το οι τα του της των τον την τους τις ένας μία μια ένα και κι ή είτε ούτε αλλά όμως μα να θα ας δεν δε μην μη " +
            "με σε στο στη στην στον στα στους στις στου στης από για προς ως σαν παρά κατά μετά πριν χωρίς που πως πώς πού πότε " +
            "όταν όπως αν εάν ότι ό,τι τι ποιος ποια ποιο ποιον ποιοι ποιους ποιες ποιανού πόσο πόση πόσα πόσοι πόσες γιατί επειδή " +
            "εγώ εσύ αυτός αυτή αυτό αυτοί αυτές αυτά αυτόν αυτήν αυτού εμείς εσείς μου σου του μας σας τους με σε μένα σένα εμένα εσένα " +
            "είμαι είσαι είναι είμαστε είστε ήμουν ήσουν ήταν ήμασταν έχω έχεις έχει έχουμε έχετε έχουν είχα είχες είχε είχαμε είχαν " +
            "κάτι κάποιος κάποια κάποιο κάπως κάπου τίποτα κανείς κανένας καμία κάθε όλα όλο όλη όλοι όλες πολύ πιο λίγο ναι όχι " +
            "εδώ εκεί τώρα τότε έτσι λοιπόν δηλαδή ακόμα ακόμη ήδη μόνο μάλλον ίσως μπορώ μπορείς μπορεί θέλω θέλεις " +
            "πες λες λέει λέω είπα είπες είπε είπαμε είπαν λέγαμε λένε ξέρεις θυμάσαι θυμάμαι θύμισέ θυμίσεις μιλήσαμε μίλησα συζητήσαμε " +
            "αναφέρθηκε αναφέραμε σχετικά ρε βρε ωραία καλά οκ εντάξει ευχαριστώ παρακαλώ γεια"
    private const val ENGLISH =
        "the a an and or but not no yes of to in on at for from with about as by is are was were be been am do does did have has had " +
            "i you he she it we they me him her us them my your his its our their this that these those what which who whom whose when " +
            "where why how can could will would should may might there here then than so if just also very said say tell talk talked remember"
    private const val GREEKLISH = "ti pou pos pote einai exei gia apo me se to ta tou tis ton tin kai na tha den poios poia ean mou sou mas eipe eipa"

    private val keys: Set<String> =
        (GREEK.split(' ') + ENGLISH.split(' ') + GREEKLISH.split(' ')).flatMapTo(HashSet()) { Phonetics.words(it).map(Phonetics::sound) }

    operator fun contains(word: String): Boolean = Phonetics.sound(word) in keys
}

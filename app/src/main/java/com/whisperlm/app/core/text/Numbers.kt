package com.whisperlm.app.core.text

/**
 * Greek numbers that were written down as they were said, in digits: «διακόσια ενενήντα ευρώ» -> «290 ευρώ».
 *
 * A small language model loses its way in long numbers in words, and two hundred and ninety become a hundred and ninety.
 * Digits it copies as they are.
 */
object Numbers {

    fun inDigits(text: String): String {
        val words = WORD.findAll(text).toList()
        val said = words.map { word -> if (word.value.length > 2) Phonetics.plain(word.value) else "" }
        if (said.none { it in KNOWN }) return text
        // «είκοσι, τρία» are two numbers, «είκοσι τρία» is one.
        fun joined(i: Int) = i in 1..words.lastIndex && words[i].range.first == words[i - 1].range.last + 2 && text[words[i].range.first - 1] == ' '

        val found = ArrayList<Found>()
        var i = 0
        while (i < words.size) {
            var end = i + 1
            while (end - i < LONGEST && joined(end)) end++
            val number = read(said.subList(i, end))
            // «Ένα» is hardly ever a number, and «χίλια δυο» is what people say when they have not counted.
            if (number.value >= 2 && !(number.value == 1002L && number.words == 2)) {
                val percent = said.subList(i + number.words, end).take(2) == PERCENT
                found += Found(i, i + number.words - 1 + if (percent) 2 else 0, number.value, percent)
            }
            i = maxOf(i + 1, i + number.words, (found.lastOrNull()?.last ?: -1) + 1)
        }

        val out = StringBuilder(text.length)
        var copied = 0
        for ((k, number) in found.withIndex()) {
            fun follows(k: Int) = k in 1..found.lastIndex && found[k].first == found[k - 1].last + 1 && joined(found[k].first)
            out.append(text, copied, words[number.first].range.first).append(written(number.value))
            if (number.percent) out.append('%')
            copied = words[number.last].range.last + 1
            // «Τρεις τέσσερις» are three or four. More of them in a row are a telephone number.
            if (follows(k + 1) && !follows(k) && !follows(k + 2) && number.first == number.last && found[k + 1].value in number.value + 1..number.value * 5 / 2) {
                out.append('-')
                copied = words[found[k + 1].first].range.first
            }
        }
        return out.append(text, copied, text.length).toString()
    }

    /** A number between the words [first] and [last]. */
    private class Found(val first: Int, val last: Int, val value: Long, val percent: Boolean)

    private class Read(val value: Long, val words: Int)

    /** The number at the beginning of these words. */
    private fun read(words: List<String>): Read {
        // «Τέσσερις διακόσια»: when people speak of money, the thousands go without saying.
        val few = upTo999(words, 0)
        val hundreds = HUNDREDS[words.getOrNull(few.words)]
        if (few.value in 2..99 && hundreds != null && hundreds > 100) return upTo999(words, few.words).let { Read(few.value * 1000 + it.value, few.words + it.words) }

        var value = 0L
        var at = 0
        for ((name, size) in SIZES) {
            val many = upTo999(words, at)
            if (many.words > 0 && words.getOrNull(at + many.words) in name) {
                value += many.value * size
                at += many.words + 1
            } else if (size == 1000L && words.getOrNull(at) in THOUSAND) {
                value += size
                at++
            }
        }
        return upTo999(words, at).let { Read(value + it.value, at + it.words) }
    }

    private fun upTo999(words: List<String>, from: Int): Read {
        var at = from
        var value = 0L
        fun take(numbers: Map<String, Long>): Boolean = numbers[words.getOrNull(at)]?.also { value += it; at++ } != null
        take(HUNDREDS)
        if (take(TENS)) take(UNITS) else take(TEENS) || take(UNITS)
        return Read(value, at - from)
    }

    /** 4200, but 15.000: with a dot in the middle a short number looks like a very small one. */
    private fun written(value: Long): String = if (value < 10_000) value.toString() else value.toString().reversed().chunked(3).joinToString(".").reversed()

    /** «διακόσιες ενενήντα τρεις χιλιάδες τετρακόσια πενήντα δύο», and nothing is longer than that. */
    private const val LONGEST = 11

    private val WORD = Regex("[\\p{L}\\p{N}]+")

    private fun numbers(vararg said: Pair<Long, String>): Map<String, Long> = said.flatMap { (value, words) -> words.split(' ').map { Phonetics.plain(it) to value } }.toMap()

    private val UNITS = numbers(
        1L to "ένα έναν ένας μία μια μιας", 2L to "δύο δυο", 3L to "τρία τρεις τριών", 4L to "τέσσερα τέσσερις τεσσάρων", 5L to "πέντε",
        6L to "έξι", 7L to "επτά εφτά", 8L to "οκτώ οχτώ", 9L to "εννέα εννιά",
    )
    private val TEENS = numbers(
        10L to "δέκα", 11L to "έντεκα ένδεκα", 12L to "δώδεκα", 13L to "δεκατρία δεκατρείς", 14L to "δεκατέσσερα δεκατέσσερις", 15L to "δεκαπέντε",
        16L to "δεκαέξι δεκάξι", 17L to "δεκαεπτά δεκαεφτά", 18L to "δεκαοκτώ δεκαοχτώ", 19L to "δεκαεννέα δεκαεννιά",
    )
    private val TENS = numbers(
        20L to "είκοσι", 30L to "τριάντα", 40L to "σαράντα", 50L to "πενήντα", 60L to "εξήντα", 70L to "εβδομήντα", 80L to "ογδόντα", 90L to "ενενήντα",
    )
    private val HUNDREDS: Map<String, Long> = numbers(100L to "εκατό εκατόν") + listOf(
        2L to "δια", 3L to "τρια", 4L to "τετρα", 5L to "πεντα", 6L to "εξα", 7L to "επτα", 7L to "εφτα", 8L to "οκτα", 8L to "οχτα", 9L to "εννια", 9L to "εννεα",
    ).flatMap { (value, stem) -> listOf("κοσια", "κοσιεσ", "κοσιοι", "κοσιουσ", "κοσιων").map { stem + it to value * 100 } }
    private val THOUSAND = setOf("χιλια", "χιλιεσ", "χιλιοι", "χιλιουσ")
    private val PERCENT = listOf("τοισ", "εκατο")
    private val SIZES = listOf(setOf("εκατομμυρια", "εκατομμυριο", "εκατομμυριων") to 1_000_000L, setOf("χιλιαδεσ", "χιλιαδων") to 1_000L)
    private val KNOWN = UNITS.keys + TEENS.keys + TENS.keys + HUNDREDS.keys + THOUSAND
}

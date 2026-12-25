package com.whisperlm.app.core.text

import java.text.Normalizer
import java.util.Locale

/**
 * Turns words into keys that are equal when the words sound the same.
 *
 * Speech recognition writes what it hears, so the same word turns up as
 * «διοίκηση», «διήκηση» and «διήκισι», and people type questions without
 * accents or in Greeklish. All of these get the same key here, which is why the
 * memory search works on keys and not on letters.
 */
object Phonetics {

    /** Words of a text, in order, without punctuation. */
    fun words(text: String): List<String> = WORD.findAll(text).map { it.value }.toList()

    /** Lower case, no accents, σ at the end like everywhere else. */
    fun plain(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        return buildString(decomposed.length) {
            for (c in decomposed) {
                if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) append(c)
            }
        }.lowercase(Locale.ROOT).replace('ς', 'σ')
    }

    /** How a word sounds, for example «Παρασκευή» and "paraskeyi" -> "paraskevi". */
    fun sound(word: String): String {
        val letters = letters(word)
        val out = StringBuilder(letters.size)
        var i = 0
        while (i < letters.size) {
            val a = letters[i]
            val b = letters.getOrNull(i + 1)
            // «άι» and «αϊ» are two sounds, «αι» is one.
            val pair = if (b != null && !a.accented && !b.split) PAIRS["${a.char}${b.char}"] else null
            when {
                pair == VOICED_U -> {
                    out.append(if (a.char == 'α' || a.char == 'a') 'a' else 'e')
                    out.append(if (letters.getOrNull(i + 2)?.let { it.char in VOICELESS } == true) 'f' else 'v')
                    i += 2
                }
                pair != null -> {
                    out.append(pair)
                    i += 2
                }
                else -> {
                    out.append(SINGLE[a.char] ?: a.char.toString())
                    i += 1
                }
            }
        }
        // Double consonants sound like one.
        val s = out.toString()
        return buildString(s.length) {
            for (c in s) if (isEmpty() || last() != c || c.isDigit()) append(c)
        }
    }

    /** The part of a word that survives inflection: γιατρός, γιατρού, γιατρό -> "giatr". */
    fun stem(word: String): String {
        val key = sound(word)
        if (key.length <= 3 || key.any { it.isDigit() }) return key
        for (ending in ENDINGS) {
            if (key.length - ending.length >= 3 && key.endsWith(ending)) return key.dropLast(ending.length)
        }
        return key
    }

    private class Letter(val char: Char, val accented: Boolean, val split: Boolean)

    private fun letters(word: String): List<Letter> {
        val decomposed = Normalizer.normalize(word.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        val out = ArrayList<Letter>(decomposed.length)
        var i = 0
        while (i < decomposed.length) {
            val c = decomposed[i++]
            var accented = false
            var split = false
            while (i < decomposed.length && Character.getType(decomposed[i]) == Character.NON_SPACING_MARK.toInt()) {
                if (decomposed[i] == '\u0308') split = true else if (decomposed[i] in ACCENTS) accented = true
                i++
            }
            if (c.isLetterOrDigit()) out += Letter(if (c == 'ς') 'σ' else c, accented, split)
        }
        return out
    }

    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}]+")
    private const val ACCENTS = "\u0301\u0300\u0342"
    private const val VOICED_U = "*"
    private const val VOICELESS = "πκτφθσχξψpktfsxc"

    private val PAIRS: Map<String, String> = mapOf(
        "ει" to "i", "οι" to "i", "υι" to "i", "αι" to "e", "ου" to "u",
        "αυ" to VOICED_U, "ευ" to VOICED_U,
        "μπ" to "b", "ντ" to "d", "γκ" to "g", "γγ" to "g", "γχ" to "nh", "τσ" to "ts", "τζ" to "ts",
        // Greeklish
        "ei" to "i", "oi" to "i", "ai" to "e", "ou" to "u", "ee" to "i", "oo" to "u",
        "ay" to VOICED_U, "ey" to VOICED_U,
        "mp" to "b", "nt" to "d", "gk" to "g", "gg" to "g",
        "th" to "th", "ph" to "f", "ch" to "h", "ck" to "k", "sh" to "s", "tz" to "ts",
    )

    private val SINGLE: Map<Char, String> = mapOf(
        'α' to "a", 'β' to "v", 'γ' to "g", 'δ' to "d", 'ε' to "e", 'ζ' to "z", 'η' to "i", 'θ' to "th",
        'ι' to "i", 'κ' to "k", 'λ' to "l", 'μ' to "m", 'ν' to "n", 'ξ' to "ks", 'ο' to "o", 'π' to "p",
        'ρ' to "r", 'σ' to "s", 'τ' to "t", 'υ' to "i", 'φ' to "f", 'χ' to "h", 'ψ' to "ps", 'ω' to "o",
        // Greeklish and English
        'y' to "i", 'w' to "o", 'c' to "k", 'q' to "k", 'x' to "h", 'j' to "ts",
    )

    /** Endings of nouns, adjectives and verbs as they sound, longest first. */
    private val ENDINGS: List<String> = listOf(
        "omaste", "omastan", "ondusan", "iondusan", "odas", "iodas",
        "isume", "asume", "ithike", "ithikan", "athike", "thikame",
        "matos", "maton", "mata", "misi",
        "ondan", "ontan", "omun", "osun", "otan",
        "usame", "usate", "usan", "usa", "use",
        "isame", "isate", "isane", "isan", "isa", "ise", "iso", "isis", "isi", "ises", "iseon",
        "ikame", "ikate", "ikane", "ikan", "ika", "ike", "ikes",
        "ame", "ate", "ete", "ume", "une", "ane", "omai", "ome", "ese", "ete", "ode", "ade", "ude", "ite",
        "eos", "eon", "eis", "ion", "ios", "iu", "ia", "io", "ius", "ies", "ias",
        "us", "os", "on", "es", "as", "is", "un", "an", "ma", "in", "en",
        "i", "u", "o", "a", "e",
        "ing", "ed", "s",
    ).distinct().sortedByDescending { it.length }
}

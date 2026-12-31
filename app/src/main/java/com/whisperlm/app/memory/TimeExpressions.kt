package com.whisperlm.app.memory

import com.whisperlm.app.core.text.Phonetics
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Finds when a question is about: «χθες», «την περασμένη Τρίτη», «τον Μάιο», «στις 12 Μαρτίου». */
object TimeExpressions {

    /** A span of days, both ends included. */
    data class Days(val from: LocalDate, val to: LocalDate) {
        fun contains(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
            val day = java.time.Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
            return day in from..to
        }
    }

    class Found(val days: Days, /** Words that were about time and not about the subject. */ val words: Set<String>)

    fun find(question: String, today: LocalDate = LocalDate.now()): Found? {
        val words = Phonetics.words(question)
        val keys = words.map(Phonetics::sound)
        for (i in keys.indices) {
            val key = keys[i]
            val used = { from: Int, to: Int -> words.subList(from.coerceAtLeast(0), (to + 1).coerceAtMost(words.size)).toSet() }

            // «12 Μαΐου», "12 May 2026"
            val month = MONTHS[key]
            if (month != null) {
                val year = keys.getOrNull(i + 1)?.toIntOrNull()?.takeIf { it in 2000..2100 }
                val day = keys.getOrNull(i - 1)?.trimEnd { !it.isDigit() }?.toIntOrNull()?.takeIf { it in 1..31 }
                val end = if (year != null) i + 1 else i
                if (day != null) {
                    val date = runCatching { LocalDate.of(year ?: today.year, month, day) }.getOrNull()
                        ?.let { if (year == null && it.isAfter(today)) it.minusYears(1) else it }
                    if (date != null) return Found(Days(date, date), used(i - 1, end))
                }
                val first = LocalDate.of(year ?: today.year, month, 1).let { if (year == null && it.isAfter(today)) it.minusYears(1) else it }
                return Found(Days(first, first.with(TemporalAdjusters.lastDayOfMonth())), used(i, end))
            }

            if (key in TODAY || key in DAY && keys.getOrNull(i - 1) in OF) return Found(Days(today, today), used(i, i))
            if (key in YESTERDAY) return Found(Days(today.minusDays(1), today.minusDays(1)), used(i, i))
            if (key in BEFORE_YESTERDAY) return Found(Days(today.minusDays(2), today.minusDays(2)), used(i, i))

            val weekday = WEEKDAYS[key]
            if (weekday != null) {
                // The last one that has passed; «σήμερα» exists for today.
                val date = today.with(TemporalAdjusters.previous(weekday))
                val from = if (keys.getOrNull(i - 1) in LAST) i - 1 else i
                return Found(Days(date, date), used(from, i))
            }

            val last = keys.getOrNull(i - 1) in LAST
            val number = keys.getOrNull(i - 1)?.let { it.toIntOrNull() ?: NUMBERS[it] }
            when (key) {
                in WEEK -> {
                    val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    return when {
                        last -> Found(Days(monday.minusWeeks(1), monday.minusDays(1)), used(i - 1, i))
                        number != null -> Found(Days(today.minusWeeks(number.toLong()), today), used(i - 1, i))
                        else -> Found(Days(monday, today), used(i, i))
                    }
                }
                in MONTH -> {
                    val first = today.withDayOfMonth(1)
                    return when {
                        last -> Found(Days(first.minusMonths(1), first.minusDays(1)), used(i - 1, i))
                        number != null -> Found(Days(today.minusMonths(number.toLong()), today), used(i - 1, i))
                        else -> Found(Days(first, today), used(i, i))
                    }
                }
                in DAYS -> if (number != null) {
                    // «πριν 3 μέρες» is one day, «τις τελευταίες 3 μέρες» is all of them.
                    val exact = keys.getOrNull(i - 2) in AGO || keys.getOrNull(i - 3) in AGO || keys.getOrNull(i + 1) in AGO
                    val from = today.minusDays(number.toLong())
                    return Found(if (exact) Days(from.minusDays(1), from.plusDays(1)) else Days(from, today), used(i - 1, i))
                }
                in WEEKEND -> {
                    val saturday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY))
                    return Found(Days(saturday, saturday.plusDays(1)), used(i, i))
                }
            }
        }
        return null
    }

    private fun keys(vararg words: String): Set<String> = words.mapTo(HashSet(), Phonetics::sound)

    private val TODAY = keys("σήμερα", "simera", "today", "απόψε", "σημερινή", "σημερινής", "σημερινό", "σημερινές", "αποψινή", "αποψινής")
    private val YESTERDAY = keys("χθες", "χτες", "xthes", "xtes", "yesterday", "ψες", "χθεσινή", "χθεσινής", "χθεσινό", "χθεσινές", "χτεσινή", "χτεσινής", "χτεσινό", "χτεσινές")
    private val BEFORE_YESTERDAY = keys("προχθές", "προχτές", "proxthes", "proxtes", "προχθεσινή", "προχθεσινής", "προχτεσινή", "προχτεσινής")
    /** «Η σύνοψη της ημέρας». */
    private val DAY = keys("ημέρας", "μέρας", "day")
    private val OF = keys("της", "the")
    private val LAST = keys("περασμένη", "περασμένο", "προηγούμενη", "προηγούμενο", "τελευταία", "τελευταίο", "last", "perasmeni", "perasmeno", "proigoumeni")
    private val WEEK = keys("εβδομάδα", "βδομάδα", "εβδομάδες", "βδομάδες", "week", "weeks", "evdomada", "vdomada")
    private val MONTH = keys("μήνα", "μήνας", "μήνες", "month", "months", "mina")
    private val DAYS = keys("μέρες", "ημέρες", "days", "meres")
    private val WEEKEND = keys("σαββατοκύριακο", "savvatokyriako", "weekend")
    private val AGO = keys("πριν", "prin", "ago")
    private val NUMBERS = mapOf(
        "μία" to 1, "δύο" to 2, "τρεις" to 3, "τέσσερις" to 4, "πέντε" to 5, "έξι" to 6, "επτά" to 7, "εφτά" to 7,
        "δέκα" to 10, "δεκαπέντε" to 15, "two" to 2, "three" to 3,
    ).mapKeys { Phonetics.sound(it.key) }

    private val WEEKDAYS: Map<String, DayOfWeek> = mapOf(
        DayOfWeek.MONDAY to listOf("Δευτέρα", "deytera", "deftera", "monday"),
        DayOfWeek.TUESDAY to listOf("Τρίτη", "triti", "tuesday"),
        DayOfWeek.WEDNESDAY to listOf("Τετάρτη", "tetarti", "wednesday"),
        DayOfWeek.THURSDAY to listOf("Πέμπτη", "pempti", "thursday"),
        DayOfWeek.FRIDAY to listOf("Παρασκευή", "paraskeyi", "paraskevi", "friday"),
        DayOfWeek.SATURDAY to listOf("Σάββατο", "savvato", "sabbato", "saturday"),
        DayOfWeek.SUNDAY to listOf("Κυριακή", "kyriaki", "kiriaki", "sunday"),
    ).flatMap { (day, names) -> names.map { Phonetics.sound(it) to day } }.toMap()

    private val MONTHS: Map<String, Int> = listOf(
        listOf("Ιανουάριο", "Ιανουάριος", "Ιανουαρίου", "Γενάρη", "Γενάρης", "january"),
        listOf("Φεβρουάριο", "Φεβρουάριος", "Φεβρουαρίου", "Φλεβάρη", "Φλεβάρης", "february"),
        listOf("Μάρτιο", "Μάρτιος", "Μαρτίου", "Μάρτη", "Μάρτης", "march"),
        listOf("Απρίλιο", "Απρίλιος", "Απριλίου", "Απρίλη", "Απρίλης", "april"),
        listOf("Μάιο", "Μάιος", "Μαΐου", "Μάη", "Μάης", "may"),
        listOf("Ιούνιο", "Ιούνιος", "Ιουνίου", "Ιούνη", "Ιούνης", "june"),
        listOf("Ιούλιο", "Ιούλιος", "Ιουλίου", "Ιούλη", "Ιούλης", "july"),
        listOf("Αύγουστο", "Αύγουστος", "Αυγούστου", "august"),
        listOf("Σεπτέμβριο", "Σεπτέμβριος", "Σεπτεμβρίου", "Σεπτέμβρη", "Σεπτέμβρης", "september"),
        listOf("Οκτώβριο", "Οκτώβριος", "Οκτωβρίου", "Οκτώβρη", "Οκτώβρης", "october"),
        listOf("Νοέμβριο", "Νοέμβριος", "Νοεμβρίου", "Νοέμβρη", "Νοέμβρης", "november"),
        listOf("Δεκέμβριο", "Δεκέμβριος", "Δεκεμβρίου", "Δεκέμβρη", "Δεκέμβρης", "december"),
    ).flatMapIndexed { i, names -> names.map { Phonetics.sound(it) to i + 1 } }.toMap()
}

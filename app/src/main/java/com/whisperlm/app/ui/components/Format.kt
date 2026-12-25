package com.whisperlm.app.ui.components

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Dates and lengths of time, in the words people use. */
object Format {
    private val greek: Locale = Locale.forLanguageTag("el")
    private val clock = DateTimeFormatter.ofPattern("HH:mm", greek)
    private val weekday = DateTimeFormatter.ofPattern("EEEE d MMMM", greek)
    private val full = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", greek)
    private val short = DateTimeFormatter.ofPattern("d MMM", greek)
    private val shortWithYear = DateTimeFormatter.ofPattern("d MMM yyyy", greek)

    private fun at(epochMs: Long): ZonedDateTime = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())

    /** «18:30» */
    fun clock(epochMs: Long): String = clock.format(at(epochMs))

    /** «Σήμερον», «Χθές», «Τρίτη 3 Μαρτίου» */
    fun day(epochMs: Long, today: LocalDate = LocalDate.now()): String {
        val date = at(epochMs).toLocalDate()
        return when {
            date == today -> "Σήμερον"
            date == today.minusDays(1) -> "Χθές"
            date.year == today.year -> weekday.format(date).replaceFirstChar { it.titlecase(greek) }
            else -> full.format(date).replaceFirstChar { it.titlecase(greek) }
        }
    }

    /** «3 Μαρ», for small places. */
    fun shortDay(epochMs: Long, today: LocalDate = LocalDate.now()): String {
        val date = at(epochMs).toLocalDate()
        return when {
            date == today -> "σήμερα"
            date == today.minusDays(1) -> "χθες"
            date.year == today.year -> short.format(date)
            else -> shortWithYear.format(date)
        }
    }

    fun dayKey(epochMs: Long): Long = at(epochMs).toLocalDate().toEpochDay()

    /** «πριν από 3 ημέρες» */
    fun ago(epochMs: Long, now: Long = System.currentTimeMillis()): String {
        val days = ChronoUnit.DAYS.between(at(epochMs).toLocalDate(), at(now).toLocalDate())
        return when {
            days <= 0L -> "σήμερα"
            days == 1L -> "χθες"
            days < 14 -> "πριν από $days ημέρες"
            days < 60 -> "πριν από ${days / 7} εβδομάδες"
            days < 700 -> "πριν από ${days / 30} μήνες"
            else -> "πριν από ${days / 365} χρόνια"
        }
    }

    /** «4:07» or «1:02:30», as on a player. */
    fun time(ms: Long): String {
        val seconds = (ms / 1000).coerceAtLeast(0)
        val h = seconds / 3600
        val m = seconds / 60 % 60
        val s = seconds % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
    }

    /** «1 ώρα και 12 λεπτά» */
    fun length(ms: Long): String {
        val seconds = ms / 1000
        val h = seconds / 3600
        val m = seconds / 60 % 60
        return when {
            seconds < 60 -> count(seconds, "δευτερόλεπτο", "δευτερόλεπτα")
            h == 0L -> count(m, "λεπτό", "λεπτά")
            m == 0L -> count(h, "ώρα", "ώρες")
            else -> "${count(h, "ώρα", "ώρες")} και ${count(m, "λεπτό", "λεπτά")}"
        }
    }

    fun count(n: Long, one: String, many: String): String = "${number(n)} ${if (n == 1L) one else many}"

    fun count(n: Int, one: String, many: String): String = count(n.toLong(), one, many)

    fun number(n: Long): String = String.format(greek, "%,d", n)
}

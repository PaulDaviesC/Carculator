package com.kdh.carculator.voice

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

/**
 * Spoken dates and times. Claimed before amounts so `25 December` and `5 pm` never become money.
 * Pure and deterministic given [nowEpochMs] and [zoneId].
 */
object DateTimeParser {
    data class Span(val first: Int, val last: Int, val epochMs: Long?, val label: String)

    data class Result(
        val spans: List<Span>,
        /** Combined date+time when every claimed span agrees; null if nothing usable was heard. */
        val epochMs: Long?,
        val heardTemporal: Boolean,
        val unresolved: Boolean
    )

    private val months = mapOf(
        "january" to 1, "february" to 2, "march" to 3, "april" to 4, "may" to 5, "june" to 6,
        "july" to 7, "august" to 8, "september" to 9, "october" to 10, "november" to 11, "december" to 12,
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "jun" to 6, "jul" to 7, "aug" to 8,
        "sep" to 9, "sept" to 9, "oct" to 10, "nov" to 11, "dec" to 12
    )
    private val weekdays = mapOf(
        "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY,
        "thursday" to DayOfWeek.THURSDAY, "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY,
        "sunday" to DayOfWeek.SUNDAY
    )
    private val slashDate = Regex("^([0-9]{1,2})[/-]([0-9]{1,2})[/-]([0-9]{2}|[0-9]{4})$")
    private val isoDate = Regex("^([0-9]{4})-([0-9]{1,2})-([0-9]{1,2})$")
    private val clock = Regex("^([0-9]{1,2})[:.]([0-9]{2})$")

    fun parse(tokens: List<String?>, nowEpochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): Result {
        val now = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId)
        val spans = mutableListOf<Span>()
        val claimed = BooleanArray(tokens.size)
        var i = 0
        while (i < tokens.size) {
            if (tokens[i] == null || claimed[i]) {
                i++
                continue
            }
            val span = matchAt(tokens, i, now)
            if (span == null) {
                i++
            } else {
                spans += span
                for (j in span.first..span.last) claimed[j] = true
                i = span.last + 1
            }
        }
        val heard = spans.isNotEmpty() || tokens.any { it in Lexicon.temporalWords || it == "today" }
        val dates = spans.filter { it.epochMs != null }
        val unresolved = spans.any { it.epochMs == null } || dates.map { dayKey(it.epochMs!!, zoneId) }.distinct().size > 1
        val epoch = when {
            unresolved || dates.isEmpty() -> null
            else -> combine(dates.map { it.epochMs!! }, now, zoneId)
        }
        return Result(spans, epoch, heard, unresolved || (heard && epoch == null))
    }

    private fun matchAt(tokens: List<String?>, index: Int, now: ZonedDateTime): Span? {
        val word = tokens[index] ?: return null
        val start = if (word in setOf("on", "at") && tokens.getOrNull(index + 1) != null) index else index
        val from = if (word in setOf("on", "at")) index + 1 else index
        val head = tokens.getOrNull(from) ?: return null

        if (head == "today") return Span(start, from, now.toInstant().toEpochMilli(), "today")
        if (head == "yesterday") return Span(start, from, now.minusDays(1).toInstant().toEpochMilli(), "yesterday")
        if (head == "tomorrow") return Span(start, from, now.plusDays(1).toInstant().toEpochMilli(), "tomorrow")

        daysAgo(tokens, from, now)?.let { return it.copy(first = if (start < from) start else it.first) }
        weekday(tokens, from, now)?.let { return it.copy(first = if (word == "on" || word == "last") start else it.first) }
        explicitDate(tokens, from, now)?.let { return it.copy(first = if (word == "on") start else it.first) }
        timeOfDay(tokens, from, now)?.let { return it.copy(first = if (word == "at") start else it.first) }

        if (word == "last" && tokens.getOrNull(index + 1) in setOf("week", "month", "year")) {
            val unit = tokens[index + 1]!!
            val shifted = when (unit) {
                "week" -> now.minusWeeks(1)
                "month" -> now.minusMonths(1)
                else -> now.minusYears(1)
            }
            return Span(index, index + 1, shifted.toInstant().toEpochMilli(), "last $unit")
        }
        if (word in months || weekdays.containsKey(word) || word == "ago") {
            return Span(index, index, null, word)
        }
        return null
    }

    private fun daysAgo(tokens: List<String?>, from: Int, now: ZonedDateTime): Span? {
        val n = numberValue(tokens.getOrNull(from)) ?: return null
        if (n < 1 || n > 366) return null
        val unit = tokens.getOrNull(from + 1) ?: return null
        if (tokens.getOrNull(from + 2) != "ago") return null
        val shifted = when (unit) {
            "day", "days" -> now.minusDays(n.toLong())
            "week", "weeks" -> now.minusWeeks(n.toLong())
            "month", "months" -> now.minusMonths(n.toLong())
            else -> return null
        }
        return Span(from, from + 2, shifted.toInstant().toEpochMilli(), "$n $unit ago")
    }

    private fun weekday(tokens: List<String?>, from: Int, now: ZonedDateTime): Span? {
        var i = from
        var last = false
        if (tokens.getOrNull(i) == "last") {
            last = true
            i++
        }
        val day = weekdays[tokens.getOrNull(i)] ?: return null
        var date = now.toLocalDate().with(TemporalAdjusters.previousOrSame(day))
        if (last && date == now.toLocalDate()) date = date.minusWeeks(1)
        val epoch = date.atTime(now.toLocalTime()).atZone(now.zone).toInstant().toEpochMilli()
        return Span(from, i, epoch, tokens[i]!!)
    }

    private fun explicitDate(tokens: List<String?>, from: Int, now: ZonedDateTime): Span? {
        val head = tokens.getOrNull(from) ?: return null
        slashDate.matchEntire(head)?.let { m ->
            val day = m.groupValues[1].toInt()
            val month = m.groupValues[2].toInt()
            val year = yearValue(m.groupValues[3]) ?: return Span(from, from, null, head)
            return dateSpan(from, from, day, month, year, now, head)
        }
        isoDate.matchEntire(head)?.let { m ->
            return dateSpan(from, from, m.groupValues[3].toInt(), m.groupValues[2].toInt(),
                m.groupValues[1].toInt(), now, head)
        }
        val dayFirst = numberValue(head)
        val monthAfter = months[tokens.getOrNull(from + 1)]
        if (dayFirst != null && monthAfter != null) {
            val yearToken = tokens.getOrNull(from + 2)
            val year = yearToken?.let { yearValue(it) }
            val last = if (year != null) from + 2 else from + 1
            return dateSpan(from, last, dayFirst, monthAfter, year ?: inferredYear(dayFirst, monthAfter, now), now,
                "$dayFirst ${tokens[from + 1]}")
        }
        val monthFirst = months[head]
        val dayAfter = numberValue(tokens.getOrNull(from + 1))
        if (monthFirst != null && dayAfter != null) {
            val yearToken = tokens.getOrNull(from + 2)
            val year = yearToken?.let { yearValue(it) }
            val last = if (year != null) from + 2 else from + 1
            return dateSpan(from, last, dayAfter, monthFirst, year ?: inferredYear(dayAfter, monthFirst, now), now,
                "$head $dayAfter")
        }
        return null
    }

    private fun timeOfDay(tokens: List<String?>, from: Int, now: ZonedDateTime): Span? {
        val head = tokens.getOrNull(from) ?: return null
        clock.matchEntire(head)?.let { m ->
            val hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].toInt()
            val meridiem = tokens.getOrNull(from + 1)
            val time = clockTime(hour, minute, meridiem) ?: return Span(from, from, null, head)
            val last = if (meridiem in setOf("am", "pm", "a.m", "p.m")) from + 1 else from
            return Span(from, last, atTime(now, time), head)
        }
        val hour = numberValue(head) ?: return null
        val next = tokens.getOrNull(from + 1)
        if (next in setOf("am", "pm", "a.m", "p.m")) {
            val time = clockTime(hour, 0, next) ?: return Span(from, from + 1, null, "$hour $next")
            return Span(from, from + 1, atTime(now, time), "$hour $next")
        }
        if (next == "o'clock" || next == "oclock") {
            val time = clockTime(hour, 0, null) ?: return null
            return Span(from, from + 1, atTime(now, time), "$hour o'clock")
        }
        return null
    }

    private fun dateSpan(first: Int, last: Int, day: Int, month: Int, year: Int, now: ZonedDateTime, label: String): Span {
        val date = try {
            LocalDate.of(year, month, day)
        } catch (_: Exception) {
            return Span(first, last, null, label)
        }
        val epoch = date.atTime(now.toLocalTime()).atZone(now.zone).toInstant().toEpochMilli()
        return Span(first, last, epoch, label)
    }

    private fun inferredYear(day: Int, month: Int, now: ZonedDateTime): Int {
        val thisYear = try {
            LocalDate.of(now.year, month, day)
        } catch (_: Exception) {
            return now.year
        }
        return if (thisYear.isAfter(now.toLocalDate())) now.year - 1 else now.year
    }

    private fun yearValue(token: String): Int? {
        val digits = token.replace(",", "")
        if (digits.length == 2 && digits.all { it.isDigit() }) return 2000 + digits.toInt()
        if (digits.length == 4 && digits.all { it.isDigit() }) return digits.toInt().takeIf { it in 1900..2100 }
        return null
    }

    private fun numberValue(token: String?): Int? {
        if (token == null) return null
        token.replace(",", "").toIntOrNull()?.let { return it }
        val match = NumberGrammar.matchAt(listOf(token), 0) ?: return null
        return try {
            match.value.intValueExact()
        } catch (_: ArithmeticException) {
            null
        }
    }

    private fun clockTime(hour: Int, minute: Int, meridiem: String?): LocalTime? {
        if (minute !in 0..59) return null
        val h = when (meridiem) {
            "am", "a.m" -> if (hour == 12) 0 else hour
            "pm", "p.m" -> if (hour == 12) 12 else hour + 12
            else -> hour
        }
        if (h !in 0..23) return null
        return LocalTime.of(h, minute)
    }

    private fun atTime(now: ZonedDateTime, time: LocalTime): Long =
        now.toLocalDate().atTime(time).atZone(now.zone).toInstant().toEpochMilli()

    private fun combine(epochs: List<Long>, now: ZonedDateTime, zoneId: ZoneId): Long {
        val zoned = epochs.map { Instant.ofEpochMilli(it).atZone(zoneId) }
        val time = zoned.map { it.toLocalTime() }.firstOrNull { it != now.toLocalTime() } ?: now.toLocalTime()
        // If every span kept the clock time of `now`, keep now's time; otherwise use the spoken time.
        val spokenTime = zoned.any { it.toLocalTime() != now.toLocalTime() }
        val chosenTime = if (spokenTime) time else now.toLocalTime()
        val chosenDate = zoned.map { it.toLocalDate() }.let { dates ->
            dates.firstOrNull { it != now.toLocalDate() } ?: dates.first()
        }
        return chosenDate.atTime(chosenTime).atZone(zoneId).toInstant().toEpochMilli()
    }

    private fun dayKey(epochMs: Long, zoneId: ZoneId): String =
        Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate().format(DateTimeFormatter.ISO_DATE)
}

package com.kdh.carculator.voice

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/**
 * Spoken dates and times. Claimed before amounts so `25 December` and `5 pm` never become money.
 * Pure and deterministic given [nowEpochMs] and [zoneId].
 */
object DateTimeParser {
    data class Span(
        val first: Int,
        val last: Int,
        val epochMs: Long?,
        val label: String,
        val hasDate: Boolean = false,
        val hasTime: Boolean = false
    )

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
    private val clockColon = Regex("^([0-9]{1,2}):([0-9]{2})$")
    private val clockDot = Regex("^([0-9]{1,2})\\.([0-9]{2})$")
    private val meridiems = setOf("am", "pm", "a.m", "p.m")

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
        val resolved = spans.filter { it.epochMs != null }
        val dateSpans = resolved.filter { it.hasDate }
        val timeSpans = resolved.filter { it.hasTime }
        val dateConflict = dateSpans.map { localDate(it.epochMs!!, zoneId) }.distinct().size > 1
        val timeConflict = timeSpans.map { localTime(it.epochMs!!, zoneId) }.distinct().size > 1
        val unresolved = spans.any { it.epochMs == null } || dateConflict || timeConflict
        val epoch = when {
            unresolved || resolved.isEmpty() -> null
            else -> combine(dateSpans, timeSpans, now, zoneId)
        }
        return Result(spans, epoch, heard, unresolved || (heard && epoch == null))
    }

    private fun matchAt(tokens: List<String?>, index: Int, now: ZonedDateTime): Span? {
        val word = tokens[index] ?: return null
        val start = index
        val from = if (word in setOf("on", "at")) index + 1 else index
        val head = tokens.getOrNull(from) ?: return null

        if (head == "today") return dateOnly(start, from, now, "today")
        if (head == "yesterday") return dateOnly(start, from, now.minusDays(1), "yesterday")
        if (head == "tomorrow") return dateOnly(start, from, now.plusDays(1), "tomorrow")

        daysAgo(tokens, from, now)?.let { return it.copy(first = start) }
        weekday(tokens, from, now)?.let { return it.copy(first = if (word == "on" || word == "last") start else it.first) }
        explicitDate(tokens, from, now)?.let { return it.copy(first = if (word == "on") start else it.first) }
        timeOfDay(tokens, from, now, precededByAt = word == "at")?.let {
            return it.copy(first = if (word == "at") start else it.first)
        }

        if (word == "last" && tokens.getOrNull(index + 1) in setOf("week", "month", "year")) {
            val unit = tokens[index + 1]!!
            val shifted = when (unit) {
                "week" -> now.minusWeeks(1)
                "month" -> now.minusMonths(1)
                else -> now.minusYears(1)
            }
            return dateOnly(index, index + 1, shifted, "last $unit")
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
        return dateOnly(from, from + 2, shifted, "$n $unit ago")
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
        return Span(from, i, epoch, tokens[i]!!, hasDate = true)
    }

    private fun explicitDate(tokens: List<String?>, from: Int, now: ZonedDateTime): Span? {
        val head = tokens.getOrNull(from) ?: return null
        slashDate.matchEntire(head)?.let { m ->
            val day = m.groupValues[1].toInt()
            val month = m.groupValues[2].toInt()
            val year = slashYear(m.groupValues[3]) ?: return Span(from, from, null, head, hasDate = true)
            return dateSpan(from, from, day, month, year, now, head)
        }
        isoDate.matchEntire(head)?.let { m ->
            return dateSpan(from, from, m.groupValues[3].toInt(), m.groupValues[2].toInt(),
                m.groupValues[1].toInt(), now, head)
        }
        val dayFirst = dayNumber(head)
        val monthAfter = months[tokens.getOrNull(from + 1)]
        if (dayFirst != null && monthAfter != null) {
            val year = spokenYear(tokens, from + 2, now)
            val last = if (year != null) from + 2 else from + 1
            return dateSpan(from, last, dayFirst, monthAfter, year ?: inferredYear(dayFirst, monthAfter, now), now,
                "$dayFirst ${tokens[from + 1]}")
        }
        val monthFirst = months[head]
        val dayAfter = dayNumber(tokens.getOrNull(from + 1))
        if (monthFirst != null && dayAfter != null) {
            val year = spokenYear(tokens, from + 2, now)
            val last = if (year != null) from + 2 else from + 1
            return dateSpan(from, last, dayAfter, monthFirst, year ?: inferredYear(dayAfter, monthFirst, now), now,
                "$head $dayAfter")
        }
        return null
    }

    private fun timeOfDay(tokens: List<String?>, from: Int, now: ZonedDateTime, precededByAt: Boolean): Span? {
        val head = tokens.getOrNull(from) ?: return null
        clockColon.matchEntire(head)?.let { m ->
            val hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].toInt()
            val meridiem = tokens.getOrNull(from + 1)?.takeIf { it in meridiems }
            val last = if (meridiem != null) from + 1 else from
            val time = clockTime(hour, minute, meridiem)
                ?: return Span(from, last, null, if (meridiem != null) "$head $meridiem" else head, hasTime = true)
            return timeOnly(from, last, now, time, head)
        }
        clockDot.matchEntire(head)?.let { m ->
            val meridiem = tokens.getOrNull(from + 1)?.takeIf { it in meridiems }
            val hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].toInt()
            // A dotted token is a clock only with am/pm, or after "at" with a valid hour and minute.
            if (meridiem == null && !precededByAt) return null
            val last = if (meridiem != null) from + 1 else from
            val time = clockTime(hour, minute, meridiem)
            if (time == null) {
                // Invalid 12-hour dotted times such as 13.30 pm stay temporal so they never become money.
                return if (meridiem != null) Span(from, last, null, "$head $meridiem", hasTime = true) else null
            }
            return timeOnly(from, last, now, time, head)
        }
        val hour = numberValue(head) ?: return null
        val next = tokens.getOrNull(from + 1)
        if (next in meridiems) {
            val time = clockTime(hour, 0, next) ?: return Span(from, from + 1, null, "$hour $next", hasTime = true)
            return timeOnly(from, from + 1, now, time, "$hour $next")
        }
        if (next == "o'clock" || next == "oclock") {
            val time = clockTime(hour, 0, null) ?: return null
            return timeOnly(from, from + 1, now, time, "$hour o'clock")
        }
        return null
    }

    private fun dateSpan(first: Int, last: Int, day: Int, month: Int, year: Int, now: ZonedDateTime, label: String): Span {
        val date = try {
            LocalDate.of(year, month, day)
        } catch (_: Exception) {
            return Span(first, last, null, label, hasDate = true)
        }
        val epoch = date.atTime(now.toLocalTime()).atZone(now.zone).toInstant().toEpochMilli()
        return Span(first, last, epoch, label, hasDate = true)
    }

    private fun dateOnly(first: Int, last: Int, at: ZonedDateTime, label: String) =
        Span(first, last, at.toInstant().toEpochMilli(), label, hasDate = true)

    private fun timeOnly(first: Int, last: Int, now: ZonedDateTime, time: LocalTime, label: String) =
        Span(first, last, now.toLocalDate().atTime(time).atZone(now.zone).toInstant().toEpochMilli(),
            label, hasTime = true)

    private fun inferredYear(day: Int, month: Int, now: ZonedDateTime): Int {
        val thisYear = try {
            LocalDate.of(now.year, month, day)
        } catch (_: Exception) {
            return now.year
        }
        return if (thisYear.isAfter(now.toLocalDate())) now.year - 1 else now.year
    }

    /** Two-digit years are accepted only in slash/dash dates such as `25/12/26`. */
    private fun slashYear(token: String): Int? {
        val digits = token.replace(",", "")
        if (digits.length == 2 && digits.all { it.isDigit() }) return 2000 + digits.toInt()
        if (digits.length == 4 && digits.all { it.isDigit() }) return digits.toInt().takeIf { it in 1900..2100 }
        return null
    }

    /** Space-separated years must be four digits near now, and not an amount before a currency marker. */
    private fun spokenYear(tokens: List<String?>, index: Int, now: ZonedDateTime): Int? {
        val token = tokens.getOrNull(index) ?: return null
        val next = tokens.getOrNull(index + 1)
        if (next != null && next in Lexicon.knownCurrencyMarkers()) return null
        val digits = token.replace(",", "")
        if (digits.length != 4 || !digits.all { it.isDigit() }) return null
        val year = digits.toInt()
        return year.takeIf { it in (now.year - 5)..(now.year + 1) }
    }

    private fun dayNumber(token: String?): Int? {
        val value = numberValue(token) ?: return null
        return value.takeIf { it in 1..31 }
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
        if (meridiem != null && hour !in 1..12) return null
        val h = when (meridiem) {
            "am", "a.m" -> if (hour == 12) 0 else hour
            "pm", "p.m" -> if (hour == 12) 12 else hour + 12
            else -> hour
        }
        if (h !in 0..23) return null
        return LocalTime.of(h, minute)
    }

    private fun combine(dateSpans: List<Span>, timeSpans: List<Span>, now: ZonedDateTime, zoneId: ZoneId): Long {
        val date = dateSpans.firstOrNull()?.let { localDate(it.epochMs!!, zoneId) } ?: now.toLocalDate()
        val time = timeSpans.firstOrNull()?.let { localTime(it.epochMs!!, zoneId) } ?: now.toLocalTime()
        return date.atTime(time).atZone(zoneId).toInstant().toEpochMilli()
    }

    private fun localDate(epochMs: Long, zoneId: ZoneId) =
        Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate()

    private fun localTime(epochMs: Long, zoneId: ZoneId) =
        Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalTime()
}

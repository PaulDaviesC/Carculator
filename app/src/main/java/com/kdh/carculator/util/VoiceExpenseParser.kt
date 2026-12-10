package com.kdh.carculator.util

import java.math.BigDecimal
import java.math.BigInteger
import java.util.Locale

object VoiceExpenseParser {
    const val MAX_TRANSCRIPT_LENGTH = 1024
    private val whitespace = Regex("\\s+")
    private val numericAmount = Regex("(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+|[0-9]{1,2}(?:,[0-9]{2})*,[0-9]{3})(?:\\.[0-9]{1,2})?")
    private val currencyStart = Regex("^(?:inr|rupees?|rs\\.?|₹)\\s*", RegexOption.IGNORE_CASE)
    private val currencyEnd = Regex("\\s*(?:inr|rupees?|rs\\.?|₹)$", RegexOption.IGNORE_CASE)
    private val small = listOf("zero", "one", "two", "three", "four", "five", "six", "seven",
        "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen",
        "sixteen", "seventeen", "eighteen", "nineteen")
    private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val scales = mapOf("thousand" to 1000L, "lakh" to 100000L, "million" to 1000000L,
        "crore" to 10000000L, "billion" to 1000000000L, "trillion" to 1000000000000L)

    data class Candidate(val amountMinor: Long?, val category: String?, val car: String?)

    fun normalize(value: String): String = value.trim().replace(whitespace, " ").lowercase(Locale.ROOT)

    fun parse(transcript: String): List<Candidate> {
        if (transcript.isBlank() || transcript.length > MAX_TRANSCRIPT_LENGTH) return emptyList()
        val normalized = normalize(transcript)
        val sentence = if (normalized.last() in ".!?") normalized.dropLast(1) else normalized
        val words = sentence.split(" ").toMutableList()
        if (words.firstOrNull() == "please") words.removeAt(0)
        if (words.firstOrNull() != "add") return emptyList()
        val candidates = mutableListOf<Candidate>()
        for (asIndex in 1 until words.size) {
            if (words[asIndex] != "as") continue
            if ("add" in words.subList(1, asIndex)) continue
            val amount = parseMoney(words.subList(1, asIndex).joinToString(" "))
            val tail = words.drop(asIndex + 1)
            val splits = listOf(tail.size) + tail.indices.filter { tail[it] == "for" }
            for (split in splits) {
                val categoryWords = tail.take(split)
                val category = when {
                    categoryWords.take(2) == listOf("cost", "of") -> categoryWords.drop(2)
                    categoryWords.lastOrNull() == "cost" -> categoryWords.dropLast(1)
                    else -> continue
                }.joinToString(" ")
                val car = if (split == tail.size) null else tail.drop(split + 1)
                    .joinToString(" ")
                if (listOfNotNull(category, car).any { it.length > 200 && "add" in it.split(" ") }) continue
                candidates += Candidate(amount, category.takeIf { it.length <= 200 && it.isNotBlank() },
                    car?.takeIf { it.length <= 200 && it.isNotBlank() })
            }
        }
        return candidates.distinct()
    }

    fun parseMoney(value: String): Long? {
        val text = normalize(value)
        val start = currencyStart.find(text)
        val end = currencyEnd.find(text)
        if (start != null && end != null) return null
        val amount = when {
            start != null -> text.substring(start.range.last + 1)
            end != null -> text.substring(0, end.range.first)
            else -> text
        }.trim()
        return parseNumericAmount(amount) ?: wordAmount(amount)?.let(::toMinor)
    }

    fun parseNumericAmount(value: String): Long? {
        if (value.length > 64 || !numericAmount.matches(value)) return null
        return value.replace(",", "").toBigDecimalOrNull()?.let(::toMinor)
    }

    private fun toMinor(amount: BigDecimal): Long? = try {
        amount.movePointRight(2).longValueExact().takeIf { it > 0 }
    } catch (_: ArithmeticException) {
        null
    }

    private fun wordAmount(value: String): BigDecimal? {
        val words = value.replace(Regex("(?<=[a-z])-(?=[a-z])"), " ").split(" ")
        val point = words.indexOf("point")
        val integerWords = if (point < 0) words else words.take(point)
        val fraction = if (point < 0) "" else {
            val digits = words.drop(point + 1)
            if (digits.size !in 1..2 || digits.any { it !in small.take(10) }) return null
            digits.joinToString("") { small.indexOf(it).toString() }
        }
        var total = BigInteger.ZERO
        var previousScale = Long.MAX_VALUE
        val group = mutableListOf<String>()
        for (word in integerWords) {
            val scale = scales[word]
            if (scale == null) {
                group += word
            } else {
                val number = groupValue(group)?.takeIf { it > 0 } ?: return null
                if (scale >= previousScale) return null
                total += BigInteger.valueOf(number.toLong()) * BigInteger.valueOf(scale)
                previousScale = scale
                group.clear()
            }
        }
        if (group.isNotEmpty()) total += BigInteger.valueOf((groupValue(group) ?: return null).toLong())
        else if (previousScale == Long.MAX_VALUE) return null
        return if (fraction.isEmpty()) total.toBigDecimal() else "$total.$fraction".toBigDecimal()
    }

    private fun groupValue(words: List<String>): Int? {
        if (words.isEmpty()) return null
        if (words.size == 1) return small.indexOf(words[0]).takeIf { it >= 0 }
            ?: tens.indexOf(words[0]).takeIf { it >= 0 }?.let { (it + 2) * 10 }
        if (words[1] == "hundred") {
            val hundreds = small.indexOf(words[0]).takeIf { it in 1..9 } ?: return null
            var remainder = words.drop(2)
            if (remainder.isEmpty()) return hundreds * 100
            if (remainder.first() == "and") remainder = remainder.drop(1)
            val low = belowHundred(remainder)?.takeIf { it > 0 } ?: return null
            return hundreds * 100 + low
        }
        return belowHundred(words)
    }

    private fun belowHundred(words: List<String>): Int? {
        if (words.size == 1) return groupValue(words)
        if (words.size != 2) return null
        val ten = tens.indexOf(words[0]).takeIf { it >= 0 } ?: return null
        val unit = small.indexOf(words[1]).takeIf { it in 1..9 } ?: return null
        return (ten + 2) * 10 + unit
    }
}

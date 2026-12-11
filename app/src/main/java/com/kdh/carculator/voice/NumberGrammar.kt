package com.kdh.carculator.voice

import java.math.BigDecimal
import java.math.BigInteger

/**
 * Exact number grammar shared by money and distances (PRD v1 "Amount structure", extended by v2
 * with digit+scale such as `5 thousand` / `1.5 lakh` and `5k`). Never rounds.
 */
object NumberGrammar {
    private val digits = Regex("(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+|[0-9]{1,2}(?:,[0-9]{2})*,[0-9]{3})(?:\\.[0-9]{1,2})?")
    private val thousands = Regex("([0-9]+(?:\\.[0-9]{1,2})?)k")
    private val small = listOf("zero", "one", "two", "three", "four", "five", "six", "seven",
        "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen",
        "sixteen", "seventeen", "eighteen", "nineteen")
    private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val scales = mapOf("thousand" to 1000L, "lakh" to 100000L, "lakhs" to 100000L,
        "million" to 1000000L, "crore" to 10000000L, "crores" to 10000000L,
        "billion" to 1000000000L, "trillion" to 1000000000000L)
    private val digitScales = mapOf("hundred" to 100L, "thousand" to 1000L, "lakh" to 100000L,
        "lakhs" to 100000L, "million" to 1000000L, "crore" to 10000000L, "crores" to 10000000L)

    /** Every word that can be part of an English number. */
    val wordSet: Set<String> = (small + tens + scales.keys + listOf("hundred", "point", "and")).toSet()
    private val wordStarts: Set<String> = (small + tens).toSet()

    /**
     * A number found at a token position. [plainDigits] is set for a single integer token, with any
     * grouping commas removed ("1,234" gives "1234"), as `EntityMatcher` does for registration endings.
     */
    data class NumberMatch(val value: BigDecimal, val length: Int, val plainDigits: String?)

    /** Typed input: digits only, valid grouping, at most two decimals, at most 64 characters. */
    fun parseTypedDecimal(text: String): BigDecimal? {
        if (text.length > 64 || !digits.matches(text)) return null
        return text.replace(",", "").toBigDecimalOrNull()
    }

    /** Longest number starting at [index]. Tokens that must not be read (claimed spans) are passed as null. */
    fun matchAt(tokens: List<String?>, index: Int): NumberMatch? =
        rawMatchAt(tokens, index)?.let { it.copy(value = canonical(it.value)) }

    /** Same number, same representation: `1.2 lakh` and `120000` are both `120000`. */
    private fun canonical(value: BigDecimal): BigDecimal =
        value.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }

    private fun rawMatchAt(tokens: List<String?>, index: Int): NumberMatch? {
        val token = tokens.getOrNull(index) ?: return null
        parseTypedDecimal(token)?.let { value ->
            val scale = tokens.getOrNull(index + 1)?.let { digitScales[it] }
            return if (scale != null) {
                NumberMatch(value.multiply(BigDecimal.valueOf(scale)), 2, null)
            } else {
                NumberMatch(value, 1, token.replace(",", "").takeIf { t -> t.all { it.isDigit() } })
            }
        }
        thousands.matchEntire(token)?.let {
            return NumberMatch(BigDecimal(it.groupValues[1]).multiply(BigDecimal.valueOf(1000)), 1, null)
        }
        if (token !in wordStarts) return null
        var end = index
        while (end < tokens.size && tokens[end]?.let { it in wordSet } == true) end++
        for (stop in end downTo index + 1) {
            val words = tokens.subList(index, stop).map { it!! }
            wordAmount(words)?.let { return NumberMatch(it, stop - index, null) }
        }
        return null
    }

    private fun wordAmount(words: List<String>): BigDecimal? {
        val point = words.indexOf("point")
        val integerWords = if (point < 0) words else words.take(point)
        val fraction = if (point < 0) "" else {
            val fractionWords = words.drop(point + 1)
            if (fractionWords.size !in 1..2 || fractionWords.any { it !in small.take(10) }) return null
            fractionWords.joinToString("") { small.indexOf(it).toString() }
        }
        var total = BigInteger.ZERO
        var previousScale = Long.MAX_VALUE
        val group = mutableListOf<String>()
        for (word in integerWords) {
            val scale = scales[word]
            if (scale == null) {
                group += word
            } else {
                val number = groupValue(group)?.takeIf { it in 1..999 } ?: return null
                if (scale >= previousScale) return null
                total += BigInteger.valueOf(number.toLong()) * BigInteger.valueOf(scale)
                previousScale = scale
                group.clear()
            }
        }
        if (group.isNotEmpty()) {
            val number = groupValue(group) ?: return null
            // "fifteen hundred" stands alone; after a scale word a group stays below a thousand.
            if (number >= 1000 && previousScale != Long.MAX_VALUE) return null
            total += BigInteger.valueOf(number.toLong())
        } else if (previousScale == Long.MAX_VALUE) return null
        return if (fraction.isEmpty()) total.toBigDecimal() else "$total.$fraction".toBigDecimal()
    }

    private fun groupValue(words: List<String>): Int? {
        if (words.isEmpty()) return null
        if (words.size == 1) return small.indexOf(words[0]).takeIf { it >= 0 }
            ?: tens.indexOf(words[0]).takeIf { it >= 0 }?.let { (it + 2) * 10 }
        val hundredAt = words.indexOf("hundred")
        if (hundredAt in 1..2) {
            // "five hundred", and the spoken-Indian "fifteen hundred" / "twenty five hundred".
            val hundreds = belowHundred(words.take(hundredAt))?.takeIf { it >= 1 } ?: return null
            if (hundredAt == 2 && hundreds < 20) return null
            var remainder = words.drop(hundredAt + 1)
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

/** INR money helpers. */
object VoiceMoney {
    /** Exact paise, positive and within `Long`; null otherwise. */
    fun toMinor(amount: BigDecimal): Long? = try {
        amount.movePointRight(2).longValueExact().takeIf { it > 0 }
    } catch (_: ArithmeticException) {
        null
    }

    /** A phrase that is exactly one amount with at most one adjacent INR marker, e.g. `Rs.5000`. */
    fun parsePhrase(text: String): Long? {
        val words = VoiceNormalizer.tokenize(text).map { it.norm }.toMutableList()
        if (words.any { it in Lexicon.otherCurrency }) return null
        val markerFirst = words.firstOrNull() in Lexicon.inrMarkers
        val markerLast = words.size > 1 && words.last() in Lexicon.inrMarkers
        if (markerFirst && markerLast) return null
        if (markerFirst) words.removeAt(0)
        if (markerLast) words.removeAt(words.lastIndex)
        val match = NumberGrammar.matchAt(words, 0) ?: return null
        if (match.length != words.size) return null
        return toMinor(match.value)
    }
}

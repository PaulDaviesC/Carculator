package com.kdh.carculator.voice

import java.math.BigDecimal
import java.math.BigInteger

/**
 * Exact number grammar shared by money and distances. Never rounds.
 *
 * Spoken forms include digit+scale (`5 thousand`, `1.5 lakh`), mixed digit+word remainders
 * (`2 thousand 500`), `and` after a scale, decimal scales (`one point five thousand`),
 * `a thousand`, `half a lakh`, `two and a half thousand`, spaced `5 k`, `lac`/`lacs`,
 * and a leading decimal point (`.5`). A match is always the longest complete phrase;
 * leftover number words after a shorter parse are reported by [unfinishedAfter] so the
 * tagger can refuse a partial amount.
 */
object NumberGrammar {
    private val digits = Regex("(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+|[0-9]{1,2}(?:,[0-9]{2})*,[0-9]{3})(?:\\.[0-9]{1,2})?")
    private val leadingDecimal = Regex("\\.[0-9]{1,2}")
    private val thousands = Regex("([0-9]+(?:\\.[0-9]{1,2})?)k")
    private val small = listOf("zero", "one", "two", "three", "four", "five", "six", "seven",
        "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen",
        "sixteen", "seventeen", "eighteen", "nineteen")
    private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val scales = mapOf("thousand" to 1000L, "lakh" to 100000L, "lakhs" to 100000L,
        "lac" to 100000L, "lacs" to 100000L,
        "million" to 1000000L, "crore" to 10000000L, "crores" to 10000000L,
        "billion" to 1000000000L, "trillion" to 1000000000000L)
    private val digitScales = mapOf("hundred" to 100L, "thousand" to 1000L, "lakh" to 100000L,
        "lakhs" to 100000L, "lac" to 100000L, "lacs" to 100000L,
        "million" to 1000000L, "crore" to 10000000L, "crores" to 10000000L)
    private val scaleWords = digitScales.keys + "k"
    private val digitWords = small.take(10).toSet() + setOf("oh")

    /** Every word that can be part of an English number. */
    val wordSet: Set<String> = (small + tens + scales.keys + listOf("hundred", "point", "and", "half")).toSet()
    private val wordStarts: Set<String> = (small + tens).toSet()
    private val phraseWords: Set<String> = wordSet + setOf("a", "k")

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

    /** Spoken digits, including a leading decimal point such as `.5`. */
    fun parseSpokenDecimal(text: String): BigDecimal? {
        parseTypedDecimal(text)?.let { return it }
        if (leadingDecimal.matches(text)) return "0$text".toBigDecimalOrNull()
        return null
    }

    /** Longest number starting at [index]. Tokens that must not be read (claimed spans) are passed as null. */
    fun matchAt(tokens: List<String?>, index: Int): NumberMatch? =
        rawMatchAt(tokens, index)?.let { it.copy(value = canonical(it.value)) }

    /**
     * True when [index] still looks like part of a number phrase that was not consumed.
     * Used to refuse a silent partial amount such as `two thousand and fifty` → 50.
     */
    fun unfinishedAfter(tokens: List<String?>, index: Int): Boolean {
        val token = tokens.getOrNull(index) ?: return false
        if (token == "and") return false
        if (token == "a") {
            val next = tokens.getOrNull(index + 1)
            return next in scaleWords || next == "half" || next in digitScales
        }
        if (token in phraseWords || token in scaleWords) return true
        if (parseSpokenDecimal(token) != null) return true
        return false
    }

    /**
     * Digit-by-digit reading such as `four five zero zero zero` or `4 5 0 0 0`.
     * Requires at least three single-digit tokens so `forty five` is left to the quantity grammar.
     */
    fun digitSequenceAt(tokens: List<String?>, index: Int): NumberMatch? {
        val digits = mutableListOf<Int>()
        var i = index
        while (i < tokens.size) {
            val token = tokens[i] ?: break
            val digit = singleDigit(token) ?: break
            digits += digit
            i++
        }
        if (digits.size < 3) return null
        val value = digits.fold(BigInteger.ZERO) { acc, d -> acc * BigInteger.TEN + BigInteger.valueOf(d.toLong()) }
        return NumberMatch(canonical(value.toBigDecimal()), digits.size, value.toString())
    }

    /** Same number, same representation: `1.2 lakh` and `120000` are both `120000`. */
    private fun canonical(value: BigDecimal): BigDecimal =
        value.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }

    private fun rawMatchAt(tokens: List<String?>, index: Int): NumberMatch? {
        val token = tokens.getOrNull(index) ?: return null
        matchArticleOrHalf(tokens, index)?.let { return it }
        parseSpokenDecimal(token)?.let { value ->
            return continueAfterQuantity(tokens, index, value, 1,
                token.replace(",", "").takeIf { t -> t.all { ch -> ch.isDigit() } })
        }
        thousands.matchEntire(token)?.let {
            return NumberMatch(BigDecimal(it.groupValues[1]).multiply(BigDecimal.valueOf(1000)), 1, null)
        }
        if (token !in wordStarts) return null
        var end = index
        while (end < tokens.size && tokens[end]?.let { it in phraseWords } == true) end++
        for (stop in end downTo index + 1) {
            val words = tokens.subList(index, stop).map { it!! }
            wordAmount(words)?.let { parsed ->
                val hasScale = words.any { it in scales || it == "hundred" || it == "k" }
                // Only an unscaled decimal ("one point five thousand") may take a following scale.
                return if (hasScale) {
                    val last = words.last()
                    val rest = if (last in scales || last == "k" || last == "hundred") {
                        remainderAfterScale(tokens, index + (stop - index), parsed)
                    } else null
                    if (rest != null) NumberMatch(parsed.add(rest.value), stop - index + rest.length, null)
                    else NumberMatch(parsed, stop - index, null)
                } else {
                    continueAfterQuantity(tokens, index, parsed, stop - index, null)
                }
            }
        }
        return null
    }

    /** `a thousand`, `half a lakh`, `two and a half thousand`. */
    private fun matchArticleOrHalf(tokens: List<String?>, index: Int): NumberMatch? {
        val token = tokens.getOrNull(index) ?: return null
        if (token == "a") {
            val scale = scaleValue(tokens.getOrNull(index + 1)) ?: return null
            return scaledWithRemainder(tokens, index, BigDecimal.valueOf(scale), 2)
        }
        if (token == "half") {
            var i = index + 1
            if (tokens.getOrNull(i) == "a") i++
            val scale = scaleValue(tokens.getOrNull(i)) ?: return null
            val value = BigDecimal.valueOf(scale).divide(BigDecimal.valueOf(2))
            return scaledWithRemainder(tokens, index, value, i - index + 1)
        }
        // "two and a half thousand"
        if (token in wordStarts || parseSpokenDecimal(token) != null) {
            val whole = when {
                parseSpokenDecimal(token) != null -> parseSpokenDecimal(token)!!
                else -> wordAmount(listOf(token)) ?: return null
            }
            var i = index + 1
            if (tokens.getOrNull(i) != "and") return null
            i++
            if (tokens.getOrNull(i) == "a") i++
            if (tokens.getOrNull(i) != "half") return null
            i++
            val scale = scaleValue(tokens.getOrNull(i)) ?: return null
            i++
            val value = whole.add(BigDecimal("0.5")).multiply(BigDecimal.valueOf(scale))
            return scaledWithRemainder(tokens, index, value, i - index)
        }
        return null
    }

    private fun scaledWithRemainder(tokens: List<String?>, index: Int, value: BigDecimal, length: Int): NumberMatch {
        val rest = remainderAfterScale(tokens, index + length, value)
        return if (rest != null) NumberMatch(value.add(rest.value), length + rest.length, null)
        else NumberMatch(value, length, null)
    }

    /**
     * After a quantity, consume a spaced `k`, a scale word, and an optional remainder
     * (`2 thousand 500`, `1.5 lakh`, `5 k`).
     */
    private fun continueAfterQuantity(tokens: List<String?>, index: Int, value: BigDecimal,
                                      length: Int, plainDigits: String?): NumberMatch {
        var i = index + length
        var v = value
        var len = length
        var scaled = false
        val next = tokens.getOrNull(i)
        if (next == "k") {
            v = v.multiply(BigDecimal.valueOf(1000))
            i++; len++; scaled = true
        } else {
            val scale = next?.let { digitScales[it] }
            if (scale != null) {
                v = v.multiply(BigDecimal.valueOf(scale))
                i++; len++; scaled = true
            }
        }
        if (scaled) {
            remainderAfterScale(tokens, i, v)?.let { rest ->
                v = v.add(rest.value)
                len += rest.length
            }
        }
        val digits = if (len == 1) plainDigits else null
        return NumberMatch(v, len, digits)
    }

    /** Optional `and` plus a remainder strictly smaller than the scale just applied. */
    private fun remainderAfterScale(tokens: List<String?>, index: Int, scaled: BigDecimal): NumberMatch? {
        var i = index
        var skippedAnd = 0
        if (tokens.getOrNull(i) == "and") {
            i++
            skippedAnd = 1
        }
        val token = tokens.getOrNull(i) ?: return null
        parseSpokenDecimal(token)?.let { digits ->
            val nextScale = tokens.getOrNull(i + 1)?.let { scaleValue(it) }
            if (nextScale != null) {
                val remainder = digits.multiply(BigDecimal.valueOf(nextScale))
                if (remainder > BigDecimal.ZERO && remainder < scaled) {
                    return NumberMatch(remainder, skippedAnd + 2, null)
                }
                return null
            }
            if (digits > BigDecimal.ZERO && digits < scaled) {
                return NumberMatch(digits, skippedAnd + 1, null)
            }
        }
        if (token in wordStarts) {
            var end = i
            while (end < tokens.size && tokens[end]?.let { it in wordSet } == true) end++
            for (stop in end downTo i + 1) {
                val words = tokens.subList(i, stop).map { it!! }
                val parsed = wordAmount(words) ?: continue
                if (parsed > BigDecimal.ZERO && parsed < scaled) {
                    return NumberMatch(parsed, skippedAnd + (stop - i), null)
                }
            }
        }
        return null
    }

    private fun scaleValue(token: String?): Long? = token?.let { digitScales[it] ?: if (it == "k") 1000L else null }

    private fun singleDigit(token: String): Int? {
        if (token.length == 1 && token[0] in '0'..'9') return token[0] - '0'
        if (token == "oh") return 0
        val index = small.indexOf(token)
        return index.takeIf { it in 0..9 }
    }

    private fun wordAmount(words: List<String>): BigDecimal? {
        if (words.isEmpty()) return null
        val point = words.indexOf("point")
        val integerWords = if (point < 0) words else words.take(point)
        val fraction = if (point < 0) "" else {
            val fractionWords = words.drop(point + 1)
            if (fractionWords.isEmpty() || fractionWords.any { it !in small.take(10) }) return null
            if (fractionWords.size !in 1..2) return null
            fractionWords.joinToString("") { small.indexOf(it).toString() }
        }
        var total = BigInteger.ZERO
        var previousScale = Long.MAX_VALUE
        val group = mutableListOf<String>()
        for (word in integerWords) {
            if (word == "and" && group.isEmpty() && previousScale != Long.MAX_VALUE) continue
            if (word == "half" || word == "a" || word == "k") return null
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

/** Money helpers for the configured currency. Minor units assume two decimal places. */
object VoiceMoney {
    /** Exact minor units, positive and within `Long`; null otherwise. */
    fun toMinor(amount: BigDecimal): Long? = try {
        amount.movePointRight(2).longValueExact().takeIf { it > 0 }
    } catch (_: ArithmeticException) {
        null
    }

    /** A phrase that is exactly one amount with at most one adjacent currency marker, e.g. `Rs.5000`. */
    fun parsePhrase(text: String, currencyCode: String = "INR"): Long? {
        val words = VoiceNormalizer.tokenize(text).map { it.norm }.toMutableList()
        if (words.any { Lexicon.isForeignCurrency(it, currencyCode) }) return null
        val markers = Lexicon.currencyMarkers(currencyCode)
        val markerFirst = words.firstOrNull() in markers
        val markerLast = words.size > 1 && words.last() in markers
        if (markerFirst && markerLast) return null
        if (markerFirst) words.removeAt(0)
        if (markerLast) words.removeAt(words.lastIndex)
        val match = NumberGrammar.matchAt(words, 0) ?: return null
        if (match.length != words.size) return null
        if (NumberGrammar.unfinishedAfter(words, match.length)) return null
        return toMinor(match.value)
    }
}

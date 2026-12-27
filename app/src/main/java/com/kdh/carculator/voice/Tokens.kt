package com.kdh.carculator.voice

import java.text.Normalizer
import java.util.Locale

/** One word of a transcript. [norm] is the comparison form; [raw] is kept only for the debug panel. */
data class Token(val raw: String, val norm: String)

/** Turns recognizer text into comparison tokens (PRD v2, interpretation rule 1). */
object VoiceNormalizer {
    const val MAX_TRANSCRIPT_LENGTH = 1024

    private val gluedPrefix = Regex("^(₹|\\$|€|£|rs\\.?|inr|usd|eur|gbp)([0-9][0-9,]*(?:\\.[0-9]+)?k?)$")
    private val gluedSuffix = Regex("^([0-9][0-9,]*(?:\\.[0-9]+)?)(₹|\\$|€|£|rs|inr|eur|gbp|km|kms|l|ltr|litres?|liters?)$")
    private val leadingDecimal = Regex("^\\.[0-9]{1,2}$")
    private const val EDGE_PUNCTUATION = ".,!?;:\"'()[]{}“”‘’…"

    fun tokenize(text: String): List<Token> {
        if (text.length > MAX_TRANSCRIPT_LENGTH) return emptyList()
        val spaced = buildString {
            for (ch in Normalizer.normalize(text, Normalizer.Form.NFKC)) {
                append(if (Character.isWhitespace(ch) || Character.isSpaceChar(ch)) ' ' else ch)
            }
        }
        val tokens = mutableListOf<Token>()
        for (piece in spaced.split(' ')) {
            if (piece.isEmpty()) continue
            for (part in splitPiece(piece)) {
                val norm = clean(part.lowercase(Locale.ROOT))
                if (norm.isNotEmpty()) tokens += Token(part, norm)
            }
        }
        return tokens
    }

    /** Comparison key for a saved name: the same normalization as speech, joined by single spaces. */
    fun nameKey(name: String): List<String> = tokenize(name).map { it.norm }

    /** Registration comparison key: letters and digits only. */
    fun registrationKey(value: String): String =
        value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun splitPiece(piece: String): List<String> {
        var value = piece
        if (value.endsWith("/-")) value = value.dropLast(2)
        val lower = value.lowercase(Locale.ROOT).trimEnd { it in EDGE_PUNCTUATION }
        gluedPrefix.matchEntire(lower)?.let { return listOf(it.groupValues[1], it.groupValues[2]) }
        gluedSuffix.matchEntire(lower)?.let { return listOf(it.groupValues[1], it.groupValues[2]) }
        if ('-' in value) {
            val parts = value.lowercase(Locale.ROOT).trim { it in EDGE_PUNCTUATION }.split('-')
            if (parts.size > 1 && parts.all { it in NumberGrammar.wordSet }) return parts
        }
        return listOf(value)
    }

    private fun clean(value: String): String {
        val strippedTerminator = value.trimEnd { it in EDGE_PUNCTUATION }
        // Keep a leading decimal point so ".5" stays half, not 5.
        if (leadingDecimal.matches(strippedTerminator) || leadingDecimal.matches(value)) {
            return if (leadingDecimal.matches(value)) value else strippedTerminator
        }
        val trimmed = value.trim { it in EDGE_PUNCTUATION }
        return if (trimmed == "&") "and" else trimmed
    }
}

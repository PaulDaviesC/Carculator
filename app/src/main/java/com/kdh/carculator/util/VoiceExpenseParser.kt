package com.kdh.carculator.util

import com.kdh.carculator.voice.NumberGrammar
import com.kdh.carculator.voice.VoiceMoney
import com.kdh.carculator.voice.VoiceNormalizer

/** Typed-amount rules for the voice review form. Speech is interpreted by `com.kdh.carculator.voice`. */
object VoiceExpenseParser {
    const val MAX_TRANSCRIPT_LENGTH = VoiceNormalizer.MAX_TRANSCRIPT_LENGTH

    /** Typed digits only: valid grouping, at most 2 decimals, positive, exact paise within `Long`. */
    fun parseNumericAmount(value: String): Long? =
        NumberGrammar.parseTypedDecimal(value)?.let(VoiceMoney::toMinor)
}

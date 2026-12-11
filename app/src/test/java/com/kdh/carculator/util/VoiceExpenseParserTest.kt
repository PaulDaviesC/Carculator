package com.kdh.carculator.util

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** The review form's typed amount. Spoken amounts are covered by `voice.VoiceGrammarTest`. */
class VoiceExpenseParserTest {
    @Test fun numericAmountsKeepExactPaiseAndGrouping() {
        mapOf("5000" to 500000L, "5,000.50" to 500050L, "1,00,000" to 10000000L,
            "0.01" to 1L, "92233720368547758.07" to Long.MAX_VALUE).forEach { (input, expected) ->
            assertWithMessage(input).that(VoiceExpenseParser.parseNumericAmount(input)).isEqualTo(expected)
        }
    }

    @Test fun unsafeNumericFormsAreNotRoundedOrPartiallyConsumed() {
        listOf("0", "-1", "+1", "5,00", "1e3", "1.001", ".50", "92233720368547758.08",
            "0".repeat(64) + "1").forEach {
            assertWithMessage(it).that(VoiceExpenseParser.parseNumericAmount(it)).isNull()
        }
    }

    @Test fun typedFieldStillRejectsWordsMarkersAndScales() {
        listOf("5 thousand", "5k", "five thousand", "Rs 5000", "₹5000", "1.5 lakh").forEach {
            assertWithMessage(it).that(VoiceExpenseParser.parseNumericAmount(it)).isNull()
        }
    }
}

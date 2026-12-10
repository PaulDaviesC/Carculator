package com.kdh.carculator.util

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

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

    @Test fun spokenNumbersAndCurrencyMarkersAreCompleteAmounts() {
        mapOf("five thousand" to 500000L, "rupees one lakh twenty thousand point five zero" to 12000050L,
            "one hundred and twenty-three INR" to 12300L, "Rs.5000" to 500000L,
            "₹0.50" to 50L, "two million three thousand" to 200300000L).forEach { (input, expected) ->
            assertWithMessage(input).that(VoiceExpenseParser.parseMoney(input)).isEqualTo(expected)
        }
    }

    @Test fun unsupportedCurrenciesAndMalformedWordsDoNotBecomeRupees() {
        listOf("dollars 5000", "5000 USD", "rupees 5000 INR", "5000 6000", "one thousand thousand",
            "one thousand one million", "thousand", "a few thousand", "one hundred and",
            "one and twenty", "one point ten", "one point five zero one", "5 thousand", "zero").forEach {
            assertWithMessage(it).that(VoiceExpenseParser.parseMoney(it)).isNull()
        }
    }

    @Test fun sentenceBoundaryRejectsUnstructuredAndOverlongInput() {
        assertThat(VoiceExpenseParser.parse("Please just put 5000 fuel Etios")).isEmpty()
        assertThat(VoiceExpenseParser.parse("add 5000 as fuel cost for " + "x".repeat(1024))).isEmpty()
        val parsed = VoiceExpenseParser.parse(" PLEASE add five thousand as Fuel cost for Etios! ")
        assertThat(parsed).containsExactly(VoiceExpenseParser.Candidate(500000, "fuel", "etios"))
    }
}

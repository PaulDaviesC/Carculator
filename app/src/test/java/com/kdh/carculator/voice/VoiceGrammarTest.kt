package com.kdh.carculator.voice

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.math.BigDecimal

class VoiceGrammarTest {
    private fun norms(text: String) = VoiceNormalizer.tokenize(text).map { it.norm }

    @Test fun normalizerFoldsSpacesCaseAndEdgePunctuation() {
        assertThat(norms(" Please,  ADD ₹5,000 as cost-of fuel for KA-01!"))
            .containsExactly("please", "add", "₹", "5,000", "as", "cost-of", "fuel", "for", "ka-01").inOrder()
        assertThat(norms("Rs.5000 5000₹ 45000km 5,000/- twenty-three Body & Paint 1.5"))
            .containsExactly("rs", "5000", "5000", "₹", "45000", "km", "5,000", "twenty", "three",
                "body", "and", "paint", "1.5").inOrder()
        assertThat(norms("ｆｕｅｌ")).containsExactly("fuel")
        assertThat(VoiceNormalizer.tokenize("x".repeat(VoiceNormalizer.MAX_TRANSCRIPT_LENGTH + 1))).isEmpty()
    }

    @Test fun spokenAmountsAreExact() {
        mapOf("five thousand" to 500000L, "rupees one lakh twenty thousand point five zero" to 12000050L,
            "one hundred and twenty-three INR" to 12300L, "Rs.5000" to 500000L, "₹0.50" to 50L,
            "two million three thousand" to 200300000L, "5 thousand" to 500000L, "5k" to 500000L,
            "1.5 lakh" to 15000000L, "fifteen hundred" to 150000L, "twenty five hundred" to 250000L,
            "2 lakhs" to 20000000L, "₹5k" to 500000L, "two thousand and fifty" to 205000L,
            "2 thousand 500" to 250000L, "one point five thousand" to 150000L,
            "two and a half thousand" to 250000L, "5 k" to 500000L, "1 lac" to 10000000L,
            "a thousand" to 100000L, "half a lakh" to 5000000L, ".5" to 50L,
            "a thousand 500" to 150000L, "a hundred and fifty" to 15000L,
            "half a lakh 500" to 5050000L, "2 lakh 50 thousand" to 25000000L).forEach { (input, expected) ->
            assertWithMessage(input).that(VoiceMoney.parsePhrase(input)).isEqualTo(expected)
        }
    }

    @Test fun unsupportedCurrenciesAndMalformedWordsDoNotBecomeRupees() {
        listOf("dollars 5000", "5000 USD", "rupees 5000 INR", "5000 6000", "one thousand thousand",
            "one thousand one million", "thousand", "a few thousand", "one hundred and",
            "one and twenty", "one point ten", "one point five zero one", "zero",
            "one thousand fifteen hundred", "fifteen hundred thousand", "1.234 lakh x").forEach {
            assertWithMessage(it).that(VoiceMoney.parsePhrase(it)).isNull()
        }
    }

    @Test fun numbersNeverRoundOrOverflow() {
        assertThat(VoiceMoney.toMinor(BigDecimal("92233720368547758.07"))).isEqualTo(Long.MAX_VALUE)
        assertThat(VoiceMoney.toMinor(BigDecimal("92233720368547758.08"))).isNull()
        assertThat(VoiceMoney.toMinor(BigDecimal("0.001"))).isNull()
        assertThat(NumberGrammar.matchAt(listOf("1,00,000", "km"), 0)!!.value).isEqualTo(BigDecimal("100000"))
        assertThat(NumberGrammar.matchAt(listOf("4,50,000"), 0)!!.value).isEqualTo(BigDecimal("450000"))
        assertThat(NumberGrammar.matchAt(listOf("5", null), 0)!!.length).isEqualTo(1)
    }
}

package com.kdh.carculator.voice

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.kdh.carculator.data.CategoryKind
import com.kdh.carculator.data.DistanceUnit
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.data.entity.ExpenseCategory
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Regression coverage for the December 2026 voice-command quick wins. */
class VoiceQuickWinsTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 12, 27, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val fuel = ExpenseCategory("SYSTEM:FUEL", "Fuel", CategoryKind.SYSTEM, createdAtEpochMs = 1)
    private val insurance = ExpenseCategory("SYSTEM:INSURANCE", "Insurance", CategoryKind.SYSTEM, createdAtEpochMs = 1)
    private val service = ExpenseCategory("SYSTEM:SERVICE", "Service", CategoryKind.SYSTEM, createdAtEpochMs = 1)
    private val etios = Car("etios", "KA-01 AB 1234", "Etios", 1, null)
    private val city = Car("city", "KA 05 NC 9392", "City", 1, null)
    private val catalog = VoiceCatalog.of(
        listOf(etios, city), listOf(fuel, insurance, service), DistanceUnit.KM, "INR", now, zone)
    private val oneCar = VoiceCatalog.of(listOf(etios), listOf(fuel, insurance), DistanceUnit.KM, "INR", now, zone)

    private fun interpret(text: String, cat: VoiceCatalog = catalog) =
        VoiceInterpreter.interpret(listOf(text), cat)

    private fun expense(text: String, cat: VoiceCatalog = catalog) =
        interpret(text, cat).commandFor(IntentId.ADD_EXPENSE) as VoiceCommand.AddExpense

    private fun odometer(text: String, cat: VoiceCatalog = catalog) =
        interpret(text, cat).commandFor(IntentId.ADD_ODOMETER_READING) as VoiceCommand.AddOdometerReading

    @Test fun expandedAmountsNeverPrefillAPartialNumber() {
        mapOf(
            "paid two thousand and fifty rupees for fuel" to 205000L,
            "paid 2 thousand 500 rupees for fuel" to 250000L,
            "paid one point five thousand rupees for fuel" to 150000L,
            "paid two and a half thousand rupees for fuel" to 250000L,
            "paid 5 k for fuel" to 500000L,
            "paid 1 lac for insurance" to 10000000L,
            "paid 500 rupees 50 paise for fuel" to 50050L,
            "paid .5 rupees for fuel" to 50L,
            "paid a thousand rupees for fuel" to 100000L,
            "paid half a lakh for insurance" to 5000000L,
            "paid 1.5 lakh for insurance" to 15000000L
        ).forEach { (text, minor) ->
            assertWithMessage(text).that(expense(text).amountMinor).isEqualTo(Slot.Resolved(minor))
        }
    }

    @Test fun incompleteArithmeticAndUnitPriceLeaveTheAmountBlank() {
        listOf(
            "paid 500 plus 200 rupees for fuel",
            "paid 20 litres of petrol at 100 rupees per litre"
        ).forEach { text ->
            val command = expense(text)
            assertWithMessage(text).that(command.amountMinor).isEqualTo(Slot.Unresolved)
            assertWithMessage(text).that(interpret(text).notices).contains(Notice.AMOUNT_INCOMPLETE)
        }
    }

    @Test fun digitByDigitOdometerAndLeadingDecimal() {
        assertThat(odometer("odometer four five zero zero zero").distance)
            .isEqualTo(Slot.Resolved(SpokenDistance(java.math.BigDecimal("45000"), DistanceUnit.KM, false)))
        assertThat(NumberGrammar.matchAt(VoiceNormalizer.tokenize(".5").map { it.norm }, 0)!!.value)
            .isEqualTo(java.math.BigDecimal("0.5"))
        assertThat(VoiceNormalizer.tokenize(".5").map { it.norm }).containsExactly(".5")
    }

    @Test fun datesAndTimesAreClaimedBeforeAmounts() {
        val dated = expense("paid 500 for fuel for Etios on 25 December")
        assertThat(dated.amountMinor).isEqualTo(Slot.Resolved(50000L))
        assertThat(dated.car).isEqualTo(Slot.Resolved("etios"))
        val expected = LocalDate.of(2026, 12, 25).atTime(15, 0).atZone(zone).toInstant().toEpochMilli()
        assertThat(dated.occurredAt).isEqualTo(Slot.Resolved(expected))

        val timed = expense("paid 500 for fuel at 5 pm")
        assertThat(timed.amountMinor).isEqualTo(Slot.Resolved(50000L))
        val fivePm = LocalDate.of(2026, 12, 27).atTime(17, 0).atZone(zone).toInstant().toEpochMilli()
        assertThat(timed.occurredAt).isEqualTo(Slot.Resolved(fivePm))

        val yesterday = expense("paid 500 for fuel yesterday")
        val y = LocalDate.of(2026, 12, 26).atTime(15, 0).atZone(zone).toInstant().toEpochMilli()
        assertThat(yesterday.occurredAt).isEqualTo(Slot.Resolved(y))
        assertThat(interpret("paid 500 for fuel yesterday").notices).contains(Notice.DATE_APPLIED)

        assertThat(expense("paid 500 for fuel 2 days ago").occurredAt)
            .isEqualTo(Slot.Resolved(LocalDate.of(2026, 12, 25).atTime(15, 0).atZone(zone).toInstant().toEpochMilli()))
        assertThat(expense("paid 500 for fuel on 25/12/2026").occurredAt)
            .isEqualTo(Slot.Resolved(expected))
    }

    @Test fun distinctiveCarsResolveInNaturalPositionsAndSoleCarIsSelected() {
        assertThat(expense("Etios fuel 500").car).isEqualTo(Slot.Resolved("etios"))
        assertThat(expense("spent 500 on fuel in Etios").car).isEqualTo(Slot.Resolved("etios"))
        assertThat(expense("paid 500 for Etios petrol").car).isEqualTo(Slot.Resolved("etios"))
        assertThat(expense("paid 500 for fuel for Etios today").car).isEqualTo(Slot.Resolved("etios"))
        assertThat(expense("for Etios with UPI fuel 500").car).isEqualTo(Slot.Resolved("etios"))
        val afterName = expense("fuel for Etios 500")
        assertThat(afterName.car).isEqualTo(Slot.Resolved("etios"))
        assertThat(afterName.amountMinor).isEqualTo(Slot.Resolved(50000L))
        assertThat(expense("fuel 500", oneCar).car).isEqualTo(Slot.Resolved("etios"))
        assertThat(expense("paid 300 parking in the city").car).isEqualTo(Slot.Suggested("city", SuggestReason.FOLLOWED_BY_WORD))
    }

    @Test fun fuzzyCarIsAChipAndArchivedLast4DoesNotSwallowAmount() {
        assertThat(expense("paid 500 for fuel for Ethios").car)
            .isEqualTo(Slot.Suggested("etios", SuggestReason.FUZZY))
        val archived = Car("old", "KA 09 ZZ 2468", "Oldie", 1, 2)
        val withArchived = VoiceCatalog.of(listOf(etios, archived), listOf(fuel), DistanceUnit.KM, "INR", now, zone)
        assertThat(expense("paid 2468 for fuel", withArchived).amountMinor).isEqualTo(Slot.Resolved(246800L))
    }

    @Test fun selfCorrectionPrefersTheLaterAmount() {
        val command = expense("paid 500 for fuel sorry 600")
        assertThat(command.amountMinor).isEqualTo(Slot.Resolved(60000L))
        assertThat(interpret("paid 500 for fuel sorry 600").analysis.correctedFrom).isEqualTo(50000L)
    }

    @Test fun negationAnywhereNeverOpensAPositiveDraft() {
        listOf(
            "can you delete the 500 fuel expense",
            "don't add 500 for fuel",
            "I didn't pay 500 for fuel",
            "paid minus 500 rupees for fuel"
        ).forEach { text ->
            assertWithMessage(text).that(interpret(text).route)
                .isEqualTo(Route.Unsupported(UnsupportedReason.EDIT_OR_QUERY))
        }
        assertThat(interpret("oil change 3500 for Etios").route)
            .isEqualTo(Route.Intent(IntentId.ADD_EXPENSE))
    }

    @Test fun configuredCurrencyMarkersAreHonoured() {
        val usd = catalog.copy(currencyCode = "USD")
        assertThat(expense("paid 50 dollars for fuel", usd).amountMinor).isEqualTo(Slot.Resolved(5000L))
        assertThat(expense("paid 50 rupees for fuel", usd).amountMinor).isEqualTo(Slot.Unresolved)
        assertThat(expense("paid 50 dollars for fuel").amountMinor).isEqualTo(Slot.Unresolved)
    }
}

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
    private val cleaning = ExpenseCategory("SYSTEM:CLEANING", "Cleaning", CategoryKind.SYSTEM, createdAtEpochMs = 1)
    private val tolls = ExpenseCategory("SYSTEM:TOLLS", "Tolls", CategoryKind.SYSTEM, createdAtEpochMs = 1)
    private val parking = ExpenseCategory("parking", "Parking", CategoryKind.USER, createdAtEpochMs = 1)
    private val etios = Car("etios", "KA-01 AB 1234", "Etios", 1, null)
    private val city = Car("city", "KA 05 NC 9392", "City", 1, null)
    private val catalog = VoiceCatalog.of(
        listOf(etios, city), listOf(fuel, insurance, service, cleaning, tolls, parking), DistanceUnit.KM, "INR", now, zone)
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

    @Test fun decimalAmountsAreNotClockTimes() {
        assertThat(expense("paid 12.50 for fuel").amountMinor).isEqualTo(Slot.Resolved(1250L))
        assertThat(expense("paid 50.00 for fuel").amountMinor).isEqualTo(Slot.Resolved(5000L))
        assertThat(expense("paid 99.99 for fuel").amountMinor).isEqualTo(Slot.Resolved(9999L))
        assertThat(interpret("paid 50.00 for fuel").notices).doesNotContain(Notice.DATE_SET_TO_NOW)
        assertThat(expense("paid 500 for fuel at 5.30 pm").occurredAt)
            .isEqualTo(Slot.Resolved(LocalDate.of(2026, 12, 27).atTime(17, 30).atZone(zone).toInstant().toEpochMilli()))
    }

    @Test fun dateAndTimeOnAnotherDayCombine() {
        val yesterdayFive = LocalDate.of(2026, 12, 26).atTime(17, 0).atZone(zone).toInstant().toEpochMilli()
        assertThat(expense("paid 500 for fuel yesterday at 5 pm").occurredAt).isEqualTo(Slot.Resolved(yesterdayFive))
        val december = LocalDate.of(2026, 12, 25).atTime(15, 30).atZone(zone).toInstant().toEpochMilli()
        assertThat(expense("paid 500 on 25 December at 3:30 pm").occurredAt).isEqualTo(Slot.Resolved(december))
        assertThat(interpret("paid 500 for fuel yesterday at 5 pm").notices).contains(Notice.DATE_APPLIED)
    }

    @Test fun followingAmountsAreNotConsumedAsYears() {
        assertThat(expense("parking on 10 May 50").amountMinor).isEqualTo(Slot.Resolved(5000L))
        assertThat(expense("petrol on 5 January 2000").amountMinor).isEqualTo(Slot.Resolved(200000L))
        val withYear = expense("paid 500 for fuel on 25 December 2026")
        assertThat(withYear.amountMinor).isEqualTo(Slot.Resolved(50000L))
        assertThat(withYear.occurredAt).isEqualTo(
            Slot.Resolved(LocalDate.of(2026, 12, 25).atTime(15, 0).atZone(zone).toInstant().toEpochMilli()))
    }

    @Test fun articleScaleRemaindersAndBareAAreSafe() {
        assertThat(expense("paid a thousand 500 rupees for fuel").amountMinor).isEqualTo(Slot.Resolved(150000L))
        assertThat(expense("paid a hundred and fifty rupees for fuel").amountMinor).isEqualTo(Slot.Resolved(15000L))
        assertThat(expense("paid half a lakh 500 for insurance").amountMinor).isEqualTo(Slot.Resolved(5050000L))
        assertThat(expense("paid 2 lakh 50 thousand for insurance").amountMinor).isEqualTo(Slot.Resolved(25000000L))
        assertThat(expense("paid 500 a wash").amountMinor).isEqualTo(Slot.Resolved(50000L))
        assertThat(expense("toll 100 a trip").amountMinor).isEqualTo(Slot.Resolved(10000L))
        assertThat(interpret("paid 500 a wash").analysis.amountIncomplete).isFalse()
    }

    @Test fun correctionsAndPaiseUseOnlyMoneyNumbers() {
        val odo = interpret("odometer 45000 km sorry 45100 km")
        assertThat(odo.analysis.money).isEqualTo(Slot.Unresolved)
        assertThat((odo.commandFor(IntentId.ADD_ODOMETER_READING) as VoiceCommand.AddOdometerReading).distance)
            .isInstanceOf(Slot.Conflict::class.java)

        val mixed = interpret("filled 40 litres sorry 500 rupees for fuel")
        assertThat(mixed.analysis.correctedFrom).isNull()
        assertThat(expense("filled 40 litres sorry 500 rupees for fuel").amountMinor).isEqualTo(Slot.Resolved(50000L))

        assertThat(expense("paid 1000 and 500 rupees 50 paise").amountMinor)
            .isInstanceOf(Slot.Conflict::class.java)
        assertThat(expense("paid 500.50 rupees 50 paise for fuel").amountMinor)
            .isEqualTo(Slot.Resolved(50050L))
    }

    @Test fun invalidMeridiemTimesAreRejected() {
        assertThat(expense("paid 500 for fuel at 13 am").occurredAt).isEqualTo(Slot.Unresolved)
        assertThat(expense("paid 500 for fuel at 0 pm").occurredAt).isEqualTo(Slot.Unresolved)
        assertThat(expense("paid 500 for fuel at 13 am").amountMinor).isEqualTo(Slot.Resolved(50000L))
    }

    @Test fun euroAndPoundTokensSplitAndMayDoesNotEatAmounts() {
        assertThat(VoiceNormalizer.tokenize("paid €50 for fuel").map { it.norm })
            .containsExactly("paid", "€", "50", "for", "fuel").inOrder()
        assertThat(VoiceNormalizer.tokenize("paid £30 for fuel").map { it.norm })
            .containsExactly("paid", "£", "30", "for", "fuel").inOrder()
        val eur = catalog.copy(currencyCode = "EUR")
        assertThat(expense("paid €50 for fuel", eur).amountMinor).isEqualTo(Slot.Resolved(5000L))
        val gbp = catalog.copy(currencyCode = "GBP")
        assertThat(expense("paid £30 for fuel", gbp).amountMinor).isEqualTo(Slot.Resolved(3000L))
        assertThat(expense("paid 500 for fuel in may").amountMinor).isEqualTo(Slot.Resolved(50000L))
        assertThat(expense("may 500 fuel").amountMinor).isEqualTo(Slot.Resolved(50000L))
    }

    @Test fun twentyFourHourTimesWorkBeforeLaterWords() {
        val at1730 = LocalDate.of(2026, 12, 27).atTime(17, 30).atZone(zone).toInstant().toEpochMilli()
        val timed = expense("paid 500 at 17:30 for fuel")
        assertThat(timed.amountMinor).isEqualTo(Slot.Resolved(50000L))
        assertThat(timed.occurredAt).isEqualTo(Slot.Resolved(at1730))

        val midnight = LocalDate.of(2026, 12, 26).atTime(0, 30).atZone(zone).toInstant().toEpochMilli()
        val overnight = expense("paid 500 at 00:30 yesterday")
        assertThat(overnight.amountMinor).isEqualTo(Slot.Resolved(50000L))
        assertThat(overnight.occurredAt).isEqualTo(Slot.Resolved(midnight))

        val dotted = expense("paid 500 at 17.30 for fuel")
        assertThat(dotted.amountMinor).isEqualTo(Slot.Resolved(50000L))
        assertThat(dotted.occurredAt).isEqualTo(Slot.Resolved(at1730))
    }

    @Test fun invalidMeridiemClockDoesNotBecomeMoneyOrConflict() {
        listOf("paid 500 at 13.30 pm", "paid 500 at 13:30 pm").forEach { text ->
            val command = expense(text)
            assertWithMessage(text).that(command.amountMinor).isEqualTo(Slot.Resolved(50000L))
            assertWithMessage(text).that(command.occurredAt).isEqualTo(Slot.Unresolved)
            assertWithMessage(text).that(interpret(text).analysis.money)
                .isNotInstanceOf(Slot.Conflict::class.java)
        }
    }

    @Test fun threeMoneyAmountsAfterSorryStayAConflict() {
        val command = expense("paid 500 sorry 600 and 700")
        assertThat(command.amountMinor).isInstanceOf(Slot.Conflict::class.java)
        assertThat((command.amountMinor as Slot.Conflict).values).containsExactly(50000L, 60000L, 70000L)
        assertThat(interpret("paid 500 sorry 600 and 700").analysis.correctedFrom).isNull()
    }
}

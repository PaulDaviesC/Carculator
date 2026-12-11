package com.kdh.carculator.voice

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class VoiceCorpusTest {
    private fun <T> check(text: String, field: String, slot: Slot<T>, expected: Expect<T>) {
        val actual: Expect<T> = when (slot) {
            is Slot.Resolved -> Expect.Value(slot.value)
            is Slot.Suggested -> Expect.Chip(slot.value)
            else -> Expect.Empty
        }
        assertWithMessage("$field for \"$text\"").that(actual).isEqualTo(expected)
    }

    @Test fun everyCaseRoutesAndFillsExactly() {
        var chooser = 0
        var empty = 0
        for (case in VoiceCorpus.cases) {
            val result = VoiceInterpreter.interpret(listOf(case.text), VoiceCorpus.catalog)
            assertWithMessage("route for \"${case.text}\"").that(result.route).isEqualTo(case.route)
            assertWithMessage("notices for \"${case.text}\"").that(result.notices).isEqualTo(case.notices)
            if (result.route is Route.Choose) chooser++
            val expense = result.commandFor(IntentId.ADD_EXPENSE) as VoiceCommand.AddExpense?
            val odometer = result.commandFor(IntentId.ADD_ODOMETER_READING) as VoiceCommand.AddOdometerReading?
            if (case.route is Route.Unsupported) {
                assertWithMessage("no draft for \"${case.text}\"").that(expense).isNull()
                assertWithMessage("no draft for \"${case.text}\"").that(odometer).isNull()
                continue
            }
            check(case.text, "car", expense!!.car, case.car)
            check(case.text, "amount", expense.amountMinor, case.amount)
            check(case.text, "category", expense.category, case.category)
            check(case.text, "distance", odometer!!.distance, case.distance)
            listOf(expense.car, expense.amountMinor, expense.category).count { it !is Slot.Resolved }.let { empty += it }
        }
        println("voice corpus: ${VoiceCorpus.cases.size} cases, chooser $chooser, unresolved expense fields $empty")
    }

    @Test fun generatedNoisyVariantsAllPrefillTheSameExpense() {
        val variants = VoiceCorpus.expenseVariants()
        for (text in variants) {
            val result = VoiceInterpreter.interpret(listOf(text), VoiceCorpus.catalog)
            assertWithMessage("route for \"$text\"").that(result.route).isEqualTo(Route.Intent(IntentId.ADD_EXPENSE))
            val command = result.commandFor(IntentId.ADD_EXPENSE) as VoiceCommand.AddExpense
            check(text, "car", command.car, Expect.Value("etios"))
            check(text, "amount", command.amountMinor, Expect.Value(500000L))
            check(text, "category", command.category, Expect.Value("SYSTEM:FUEL"))
        }
        println("voice corpus: ${variants.size} generated variants")
    }

    @Test fun onlyTheTopHypothesisFillsFields() {
        val result = VoiceInterpreter.interpret(listOf("hello there", "add 5000 as fuel cost for Etios"),
            VoiceCorpus.catalog)
        assertWithMessage("route").that(result.route)
            .isEqualTo(Route.Unsupported(UnsupportedReason.NOTHING_FOUND))
        assertWithMessage("alternates").that(result.alternates).containsExactly("add 5000 as fuel cost for Etios")
    }
}

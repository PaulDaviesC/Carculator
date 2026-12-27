package com.kdh.carculator.util

import com.google.common.truth.Truth.assertThat
import com.kdh.carculator.data.CategoryKind
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.data.entity.ExpenseCategory
import org.junit.Test

class VoiceExpenseDraftTest {
    private val car = Car("etios", "KA-01 AB 1234", "Etios", 1, null)
    private val fuel = ExpenseCategory("fuel", "Fuel", CategoryKind.SYSTEM, createdAtEpochMs = 1)

    private fun resolve(text: String, cars: List<Car> = listOf(car),
        categories: List<ExpenseCategory> = listOf(fuel)) = VoiceExpenseDraft.resolve(text, cars, categories)

    @Test fun exampleResolvesUniqueExistingEntities() {
        assertThat(resolve("Please add rupees 5000 as cost of fuel for Etios"))
            .isEqualTo(VoiceExpenseDraft(500000, "etios", "fuel"))
        assertThat(resolve("add 5,000 as fuel cost for ka01ab1234"))
            .isEqualTo(VoiceExpenseDraft(500000, "etios", "fuel"))
    }

    @Test fun missingOrAmbiguousCarIsNotInferred() {
        // Sole active car is selected when none is named.
        assertThat(resolve("add 5000 as cost of Fuel").carId).isEqualTo("etios")
        assertThat(resolve("add 5000 as fuel cost for Etios",
            listOf(car, car.copy(id = "other", registrationNumber = "OTHER"))).carId).isNull()
        assertThat(resolve("add 5000 as fuel cost for Etio").carId).isNull()
        assertThat(resolve("add 5000 as fuel cost for Etios", listOf(car.copy(archivedAtEpochMs = 2))).carId).isNull()
    }

    @Test fun invalidAmountPreservesKnownFieldsAndDeletedCategoryStaysUnselected() {
        assertThat(resolve("add dollars 5000 as fuel cost for Etios"))
            .isEqualTo(VoiceExpenseDraft(null, "etios", "fuel"))
        assertThat(resolve("add 5000 as fuel cost for Etios", categories = listOf(fuel.copy(isDeleted = true))))
            .isEqualTo(VoiceExpenseDraft(500000, "etios", null))
        assertThat(resolve("add 5000 as fuel cost for Etios",
            categories = listOf(fuel, fuel.copy(id = "duplicate", name = " FUEL "))).categoryId).isNull()
    }

    @Test fun ambiguousGrammarDoesNotPickAnEntityOrRunMultipleCommands() {
        assertThat(resolve("add 5000 as cost of fuel for Etios",
            categories = listOf(fuel, fuel.copy(id = "long", name = "Fuel for Etios"))))
            .isEqualTo(VoiceExpenseDraft(500000, null, null))
        assertThat(resolve("add 5000 as fuel cost for Etios ${"and ".repeat(60)}add 200 as fuel cost for Etios"))
            .isEqualTo(VoiceExpenseDraft(null, null, null))
    }

    @Test fun commandWordsInExactSavedNamesRemainEligible() {
        assertThat(resolve("add 5000 as cost of Add on for Etios",
            categories = listOf(fuel.copy(name = "Add on"))))
            .isEqualTo(VoiceExpenseDraft(500000, "etios", "fuel"))
        assertThat(resolve("add 5000 as fuel cost for Add car",
            cars = listOf(car.copy(name = "Add car"))))
            .isEqualTo(VoiceExpenseDraft(500000, "etios", "fuel"))
    }

    @Test fun incompleteAndOverlongSlotsDoNotDiscardOtherReliableFields() {
        assertThat(resolve("add as fuel cost for Etios"))
            .isEqualTo(VoiceExpenseDraft(null, "etios", "fuel"))
        assertThat(resolve("add 5000 as cost for Etios"))
            .isEqualTo(VoiceExpenseDraft(500000, "etios", null))
        assertThat(resolve("add 5000 as ${"x".repeat(201)} cost for Etios"))
            .isEqualTo(VoiceExpenseDraft(500000, "etios", null))
    }
}

package com.kdh.carculator.voice

import com.google.common.truth.Truth.assertThat
import com.kdh.carculator.data.CategoryKind
import com.kdh.carculator.data.DistanceUnit
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.data.entity.ExpenseCategory
import org.junit.Test

class EntityMatcherTest {
    private val etios = Car("etios", "KA-01 AB 1234", "Etios", 1, null)
    private val tolls = ExpenseCategory("SYSTEM:TOLLS", "Tolls", CategoryKind.SYSTEM, createdAtEpochMs = 1)
    private val fuel = ExpenseCategory("SYSTEM:FUEL", "Fuel", CategoryKind.SYSTEM, createdAtEpochMs = 1)

    private fun interpret(text: String, cars: List<Car> = listOf(etios), categories: List<ExpenseCategory>) =
        VoiceInterpreter.interpret(listOf(text), VoiceCatalog.of(cars, categories, DistanceUnit.KM)).analysis

    @Test fun userCategoryNamedLikeASynonymWinsOverTheSynonym() {
        val userToll = ExpenseCategory("mine", "Toll", CategoryKind.USER, createdAtEpochMs = 1)
        assertThat(interpret("add 300 toll for Etios", categories = listOf(tolls, userToll)).category)
            .isEqualTo(Slot.Resolved("mine"))
        assertThat(interpret("add 300 toll for Etios", categories = listOf(tolls)).category)
            .isEqualTo(Slot.Resolved("SYSTEM:TOLLS"))
    }

    @Test fun synonymsOfDeletedSystemCategoriesDoNothing() {
        assertThat(interpret("add 300 petrol for Etios", categories = listOf(fuel.copy(isDeleted = true))).category)
            .isEqualTo(Slot.Unresolved)
    }

    @Test fun ambiguousWordsAreNotSynonyms() {
        listOf("premium", "fill", "filling", "meter").forEach {
            assertThat(interpret("add 300 $it for Etios", categories = listOf(fuel)).category).isEqualTo(Slot.Unresolved)
        }
    }

    @Test fun carOverlappingACategoryLeavesBothUnresolved() {
        val longName = fuel.copy(id = "long", name = "Fuel for Etios")
        val analysis = interpret("add 5000 as cost of fuel for Etios", categories = listOf(fuel, longName))
        assertThat(analysis.car).isInstanceOf(Slot.Conflict::class.java)
        assertThat(analysis.category).isInstanceOf(Slot.Conflict::class.java)
    }

    @Test fun commandWordsInsideSavedNamesAreNotCommands() {
        val addOn = ExpenseCategory("addon", "Add on", CategoryKind.USER, createdAtEpochMs = 1)
        val analysis = interpret("add 5000 as cost of Add on for Etios", categories = listOf(addOn))
        assertThat(analysis.negative).isNull()
        assertThat(analysis.category).isEqualTo(Slot.Resolved("addon"))
    }

    @Test fun registrationsMatchSpacedHyphenatedOrJoined() {
        listOf("KA 01 AB 1234", "ka-01-ab-1234", "KA01AB1234", "K A 0 1 A B 1 2 3 4").forEach {
            assertThat(interpret("add 300 fuel for $it", categories = listOf(fuel)).car).isEqualTo(Slot.Resolved("etios"))
        }
    }

    @Test fun twoCarsWithTheSameNameStayUnresolved() {
        val twin = etios.copy(id = "twin", registrationNumber = "KA 09 ZZ 0001")
        assertThat(interpret("add 300 fuel for Etios", listOf(etios, twin), listOf(fuel)).car)
            .isInstanceOf(Slot.Conflict::class.java)
    }

    @Test fun archivedExactMatchSuppressesTheChip() {
        val old = Car("old", "KA 09 ZZ 0002", "Etios Old", 1, 2)
        assertThat(interpret("add 300 fuel Etios Old", listOf(etios, old), listOf(fuel)).car).isEqualTo(Slot.Unresolved)
        assertThat(interpret("add 300 fuel Etios", listOf(etios, old), listOf(fuel)).car)
            .isEqualTo(Slot.Suggested("etios", SuggestReason.MARKERLESS))
    }
}

package com.kdh.carculator.util

import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.data.entity.ExpenseCategory

data class VoiceExpenseDraft(val amountMinor: Long?, val carId: String?, val categoryId: String?) {
    companion object {
        fun resolve(text: String, cars: List<Car>, categories: List<ExpenseCategory>): VoiceExpenseDraft {
            val activeCars = cars.filter { it.archivedAtEpochMs == null }
            val activeCategories = categories.filterNot { it.isDeleted }
            fun categoryMatches(name: String?) = activeCategories.filter {
                name != null && VoiceExpenseParser.normalize(it.name) == VoiceExpenseParser.normalize(name)
            }
            fun carMatches(name: String?) = activeCars.filter {
                name != null && (it.name?.let(VoiceExpenseParser::normalize) == VoiceExpenseParser.normalize(name) ||
                    registration(it.registrationNumber) == registration(name))
            }
            val candidates = VoiceExpenseParser.parse(text).filter { candidate ->
                !(candidate.category?.split(" ")?.contains("add") == true &&
                    categoryMatches(candidate.category).isEmpty()) &&
                    !(candidate.car?.split(" ")?.contains("add") == true &&
                        carMatches(candidate.car).isEmpty())
            }
            val hasKnownExplicitCategory = candidates.any { it.car != null && categoryMatches(it.category).isNotEmpty() }
            val resolved = candidates.filterNot {
                it.car == null && hasKnownExplicitCategory && categoryMatches(it.category).isEmpty()
            }.map {
                VoiceExpenseDraft(it.amountMinor, carMatches(it.car).singleOrNull()?.id,
                    categoryMatches(it.category).singleOrNull()?.id)
            }
            fun <T> agreed(values: List<T?>): T? = values.distinct().singleOrNull()
            return VoiceExpenseDraft(agreed(resolved.map { it.amountMinor }),
                agreed(resolved.map { it.carId }), agreed(resolved.map { it.categoryId }))
        }

        private fun registration(value: String) = VoiceExpenseParser.normalize(value)
            .replace(" ", "").replace("-", "")
    }
}

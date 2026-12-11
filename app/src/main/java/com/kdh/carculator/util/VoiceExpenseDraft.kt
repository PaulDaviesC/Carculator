package com.kdh.carculator.util

import com.kdh.carculator.data.DistanceUnit
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.data.entity.ExpenseCategory
import com.kdh.carculator.voice.IntentId
import com.kdh.carculator.voice.VoiceCatalog
import com.kdh.carculator.voice.VoiceCommand
import com.kdh.carculator.voice.VoiceInterpreter
import com.kdh.carculator.voice.resolvedValue

/** The expense fields a sentence resolves outright. Suggestions and conflicts are left out. */
data class VoiceExpenseDraft(val amountMinor: Long?, val carId: String?, val categoryId: String?) {
    companion object {
        fun resolve(text: String, cars: List<Car>, categories: List<ExpenseCategory>): VoiceExpenseDraft {
            val interpretation = VoiceInterpreter.interpret(listOf(text),
                VoiceCatalog.of(cars, categories, DistanceUnit.KM))
            val command = interpretation.commandFor(IntentId.ADD_EXPENSE) as? VoiceCommand.AddExpense
                ?: return VoiceExpenseDraft(null, null, null)
            return VoiceExpenseDraft(command.amountMinor.resolvedValue, command.car.resolvedValue,
                command.category.resolvedValue)
        }
    }
}

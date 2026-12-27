package com.kdh.carculator.voice

/** One voice action: how strongly the sentence asks for it, and how its fields are filled. */
interface IntentSpec {
    val id: IntentId
    fun evidence(analysis: Analysis): Tier
    fun fill(analysis: Analysis, bare: BareNumber): VoiceCommand
}

object AddExpenseSpec : IntentSpec {
    override val id = IntentId.ADD_EXPENSE

    override fun evidence(analysis: Analysis) =
        if (analysis.currencyMarkedMoney || analysis.categoryTagged || analysis.expenseCue) Tier.STRONG else Tier.NONE

    override fun fill(analysis: Analysis, bare: BareNumber): VoiceCommand {
        val money = analysis.money
        val amount = when {
            !analysis.moneyIsBare || bare == BareNumber.PREFILL -> money
            bare == BareNumber.CHIP && money is Slot.Resolved -> Slot.Suggested(money.value, SuggestReason.BARE_NUMBER)
            // A possible year is already a chip.
            bare == BareNumber.CHIP && money is Slot.Suggested -> money
            else -> Slot.Unresolved
        }
        return VoiceCommand.AddExpense(analysis.car, amount, analysis.category, analysis.occurredAt)
    }
}

object AddOdometerSpec : IntentSpec {
    override val id = IntentId.ADD_ODOMETER_READING

    override fun evidence(analysis: Analysis) =
        if (analysis.distances.isNotEmpty() && !analysis.efficiency) Tier.STRONG else Tier.NONE

    override fun fill(analysis: Analysis, bare: BareNumber): VoiceCommand {
        val distances = analysis.distances.distinct()
        val distance: Slot<SpokenDistance> = when {
            analysis.efficiency -> Slot.Unresolved
            distances.size == 1 -> Slot.Resolved(distances[0])
            distances.size > 1 -> Slot.Conflict(distances)
            analysis.bareNumber != null && bare == BareNumber.CHIP -> Slot.Suggested(
                SpokenDistance(analysis.bareNumber, analysis.distanceUnit, unitSpoken = false), SuggestReason.BARE_NUMBER)
            else -> Slot.Unresolved
        }
        return VoiceCommand.AddOdometerReading(analysis.car, distance, analysis.occurredAt)
    }
}

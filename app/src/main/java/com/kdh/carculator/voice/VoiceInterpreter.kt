package com.kdh.carculator.voice

/**
 * Local, deterministic voice interpreter (PRD v2): decide the action first, then fill that action's
 * fields from the user's own cars and categories. Pure; no I/O and no logging.
 */
object VoiceInterpreter {
    const val MAX_HYPOTHESES = 5

    val specs: List<IntentSpec> = listOf(AddExpenseSpec, AddOdometerSpec)

    fun spec(id: IntentId): IntentSpec = specs.first { it.id == id }

    fun interpret(hypotheses: List<String>, catalog: VoiceCatalog): Interpretation {
        val tokens = VoiceNormalizer.tokenize(hypotheses.firstOrNull().orEmpty())
        val analysis = Tagger.analyze(tokens, catalog)
        val route = route(analysis)
        val notices = buildSet {
            if (analysis.occurredAt is Slot.Resolved && route !is Route.Unsupported) add(Notice.DATE_APPLIED)
            else if (analysis.temporal && route !is Route.Unsupported) add(Notice.DATE_SET_TO_NOW)
            if (analysis.amountIncomplete && route !is Route.Unsupported) add(Notice.AMOUNT_INCOMPLETE)
            if (route == Route.Intent(IntentId.ADD_EXPENSE) && analysis.distances.isNotEmpty()) {
                add(Notice.DISTANCE_NOT_SAVED)
            }
        }
        return Interpretation(route, notices, analysis, hypotheses.drop(1).take(MAX_HYPOTHESES - 1))
    }

    private fun route(analysis: Analysis): Route {
        analysis.negative?.let { return Route.Unsupported(it) }
        val expense = AddExpenseSpec.evidence(analysis) == Tier.STRONG
        val odometer = AddOdometerSpec.evidence(analysis) == Tier.STRONG
        if (analysis.efficiency && (analysis.distances.isNotEmpty() || !expense)) {
            return Route.Unsupported(UnsupportedReason.FUEL_EFFICIENCY)
        }
        if (!analysis.anythingTagged) return Route.Unsupported(UnsupportedReason.NOTHING_FOUND)
        return when {
            expense && !odometer -> Route.Intent(IntentId.ADD_EXPENSE)
            odometer && !expense -> Route.Intent(IntentId.ADD_ODOMETER_READING)
            expense && analysis.money !is Slot.Unresolved && analysis.categoryTagged ->
                Route.Intent(IntentId.ADD_EXPENSE)
            else -> Route.Choose(listOf(IntentId.ADD_EXPENSE, IntentId.ADD_ODOMETER_READING))
        }
    }
}

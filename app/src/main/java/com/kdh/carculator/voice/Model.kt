package com.kdh.carculator.voice

import com.kdh.carculator.data.DistanceUnit
import java.math.BigDecimal

enum class TagKind { CAR, CATEGORY, MONEY, DISTANCE, VOLUME, NUMBER, CURRENCY_OTHER, CUE, NEGATIVE_CUE, TEMPORAL }

/** A claimed token range `first..last` (inclusive). [label] is for the debug panel only. */
data class Tag(val kind: TagKind, val first: Int, val last: Int, val label: String)

enum class SuggestReason { MARKERLESS, FOLLOWED_BY_WORD, LAST4, BARE_NUMBER, YEAR, FUZZY, CORRECTION, CONFLICT }

/** The outcome for one field. Only [Resolved] may prefill; [Suggested] becomes a chip. */
sealed interface Slot<out T> {
    data class Resolved<T>(val value: T) : Slot<T>
    data class Suggested<T>(val value: T, val reason: SuggestReason) : Slot<T>
    data class Conflict<T>(val values: List<T>) : Slot<T>
    data object Unresolved : Slot<Nothing>
}

val <T> Slot<T>.resolvedValue: T? get() = (this as? Slot.Resolved<T>)?.value
val <T> Slot<T>.suggestedValue: T? get() = (this as? Slot.Suggested<T>)?.value

enum class Tier { NONE, STRONG }

/** What a number without a unit or currency marker may do for the action being filled. */
enum class BareNumber { PREFILL, CHIP, IGNORE }
enum class IntentId { ADD_EXPENSE, ADD_ODOMETER_READING }

data class SpokenDistance(val value: BigDecimal, val unit: DistanceUnit, val unitSpoken: Boolean)

sealed interface VoiceCommand {
    data class AddExpense(
        val car: Slot<String>,
        val amountMinor: Slot<Long>,
        val category: Slot<String>,
        val occurredAt: Slot<Long> = Slot.Unresolved
    ) : VoiceCommand

    data class AddOdometerReading(
        val car: Slot<String>,
        val distance: Slot<SpokenDistance>,
        val occurredAt: Slot<Long> = Slot.Unresolved
    ) : VoiceCommand
}

enum class UnsupportedReason { EDIT_OR_QUERY, INCOME, FUEL_EFFICIENCY, MULTI_COMMAND, NOTHING_FOUND }

sealed interface Route {
    data class Intent(val id: IntentId) : Route
    data class Choose(val candidates: List<IntentId>) : Route
    data class Unsupported(val reason: UnsupportedReason) : Route
}

enum class Notice { DATE_SET_TO_NOW, DATE_APPLIED, DISTANCE_NOT_SAVED, AMOUNT_INCOMPLETE }

/** Everything the interpreter found in the top hypothesis. Pure data; never logged. */
data class Analysis(
    val tokens: List<Token>,
    val tags: List<Tag>,
    val car: Slot<String>,
    val category: Slot<String>,
    /** Money outcome; [moneyIsBare] marks a number without a currency marker. */
    val money: Slot<Long>,
    val moneyIsBare: Boolean,
    val distances: List<SpokenDistance>,
    /** The single bare number, offered as a chip when the action was chosen rather than routed. */
    val bareNumber: BigDecimal?,
    val expenseCue: Boolean,
    val currencyMarkedMoney: Boolean,
    val categoryTagged: Boolean,
    val efficiency: Boolean,
    val negative: UnsupportedReason?,
    val temporal: Boolean,
    val anythingTagged: Boolean,
    val distanceUnit: DistanceUnit,
    val occurredAt: Slot<Long> = Slot.Unresolved,
    val amountIncomplete: Boolean = false,
    val currencyCode: String = "INR",
    /** Earlier amount offered as a chip after a spoken self-correction. */
    val correctedFrom: Long? = null
)

data class Interpretation(
    val route: Route,
    val notices: Set<Notice>,
    val analysis: Analysis,
    /** Alternate hypotheses: debug panel only until Phase 1b. */
    val alternates: List<String>
) {
    /**
     * Fill [id]'s fields. A bare number prefills only when the router sent the request straight to [id],
     * is a chip when the user picked [id] in the chooser, and is ignored otherwise.
     */
    fun commandFor(id: IntentId): VoiceCommand? {
        val bare = when (route) {
            is Route.Unsupported -> return null
            Route.Intent(id) -> BareNumber.PREFILL
            is Route.Choose -> BareNumber.CHIP
            else -> BareNumber.IGNORE
        }
        return VoiceInterpreter.spec(id).fill(analysis, bare)
    }

    /** Multi-line explanation for the debug panel. Never logged. */
    fun trace(): String = buildString {
        appendLine("route: $route")
        if (notices.isNotEmpty()) appendLine("notices: $notices")
        appendLine("tiers: " + VoiceInterpreter.specs.joinToString { "${it.id}=${it.evidence(analysis)}" })
        appendLine("tokens: " + analysis.tokens.joinToString(" ") { it.norm })
        analysis.tags.forEach { appendLine("tag ${it.kind} [${it.first}..${it.last}] ${it.label}") }
        appendLine("car: ${analysis.car}")
        appendLine("category: ${analysis.category}")
        appendLine("money: ${analysis.money}${if (analysis.moneyIsBare) " (bare)" else ""}")
        appendLine("date: ${analysis.occurredAt}")
        appendLine("distances: ${analysis.distances}")
        alternates.forEachIndexed { index, text -> appendLine("alternate ${index + 1}: $text") }
    }.trimEnd()
}

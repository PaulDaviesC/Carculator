package com.kdh.carculator.voice

import java.math.BigDecimal

/** Claim order and cues (PRD v2, interpretation rules 3 and 4, and fill rule 6). */
object Tagger {
    private class NumberSpan(val first: Int, val last: Int, val match: NumberGrammar.NumberMatch)
    private val yearDigits = Regex("(?:19|20)[0-9]{2}")

    fun analyze(tokens: List<Token>, catalog: VoiceCatalog): Analysis {
        val norms = tokens.map { it.norm }
        val start = if (norms.firstOrNull() == "please") 1 else 0
        val entities = EntityMatcher.match(norms, catalog)
        val claimed = BooleanArray(norms.size)
        val tags = mutableListOf<Tag>()
        fun claim(first: Int, last: Int, kind: TagKind, label: String) {
            for (i in first..last) claimed[i] = true
            tags += Tag(kind, first, last, label)
        }
        entities.cars.forEach { claim(it.first, it.last, TagKind.CAR, it.ids.sorted().joinToString("|")) }
        entities.categories.forEach { claim(it.first, it.last, TagKind.CATEGORY, it.ids.sorted().joinToString("|")) }

        fun free(i: Int): String? = norms.getOrNull(i)?.takeIf { !claimed[i] }

        // Numbers, longest first from the left, over tokens no entity claimed.
        val view = norms.indices.map { free(it) }
        val numbers = mutableListOf<NumberSpan>()
        var index = 0
        while (index < view.size) {
            val match = NumberGrammar.matchAt(view, index)
            if (match == null) index++ else {
                numbers += NumberSpan(index, index + match.length - 1, match)
                index += match.length
            }
        }
        fun odometerCueBefore(first: Int): Boolean {
            val previous = free(first - 1) ?: return false
            if (previous in Lexicon.odometerCues) return true
            return previous in Lexicon.odometerConnectors && free(first - 2) in Lexicon.odometerCues
        }
        val carEnds = (entities.cars + entities.archivedCars).map { it.last }.toSet()
        val distances = mutableListOf<SpokenDistance>()
        val marked = mutableListOf<Pair<BigDecimal, Boolean>>()
        val bare = mutableListOf<BigDecimal>()
        var bareYear = false
        val markedStarts = mutableSetOf<Int>()
        for (number in numbers) {
            val after = number.last + 1
            val value = number.match.value
            val spokenUnit = free(after)?.let { Lexicon.distanceUnits[it] }
            when {
                spokenUnit != null -> {
                    distances += SpokenDistance(value, spokenUnit, unitSpoken = true)
                    claim(number.first, after, TagKind.DISTANCE, "${value.toPlainString()} $spokenUnit")
                }
                odometerCueBefore(number.first) -> {
                    distances += SpokenDistance(value, catalog.distanceUnit, unitSpoken = false)
                    claim(number.first, number.last, TagKind.DISTANCE, "${value.toPlainString()} (app unit)")
                }
                free(after) in Lexicon.volumeUnits ->
                    claim(number.first, after, TagKind.VOLUME, value.toPlainString())
                free(number.first - 1) in Lexicon.otherCurrency || free(after) in Lexicon.otherCurrency ->
                    claim(number.first, number.last, TagKind.NUMBER, "other currency")
                free(number.first - 1) in Lexicon.inrMarkers || free(after) in Lexicon.inrMarkers -> {
                    val before = free(number.first - 1) in Lexicon.inrMarkers
                    val following = free(after) in Lexicon.inrMarkers
                    marked += value to (before && following)
                    markedStarts += if (before) number.first - 1 else number.first
                    claim(if (before) number.first - 1 else number.first, if (following) after else number.last,
                        TagKind.MONEY, "INR ${value.toPlainString()}")
                }
                number.first - 1 in carEnds ->
                    claim(number.first, number.last, TagKind.NUMBER, "after a car name")
                number.match.plainDigits?.let { it.length == 4 && it in entities.anyLast4 } == true ->
                    claim(number.first, number.last, TagKind.NUMBER, "registration last 4")
                else -> {
                    bare += value
                    // Requester decision: "insurance for 2025" may name a year, so it is only a chip.
                    val year = free(number.first - 1) in Lexicon.yearIntroducers &&
                        number.match.plainDigits?.let { yearDigits.matches(it) } == true
                    if (year) bareYear = true
                    claim(number.first, number.last, TagKind.MONEY,
                        "${if (year) "bare year" else "bare"} ${value.toPlainString()}")
                }
            }
        }

        val otherCurrency = norms.indices.any { free(it) in Lexicon.otherCurrency }
        norms.indices.filter { free(it) in Lexicon.otherCurrency }
            .forEach { claim(it, it, TagKind.CURRENCY_OTHER, norms[it]) }
        val money: Slot<Long>
        val moneyIsBare: Boolean
        when {
            otherCurrency -> { money = Slot.Unresolved; moneyIsBare = false }
            marked.isNotEmpty() -> {
                val values = marked.map { VoiceMoney.toMinor(it.first) }
                money = when {
                    marked.any { it.second } || values.distinct().size > 1 -> Slot.Conflict(values.filterNotNull().distinct())
                    values[0] == null -> Slot.Unresolved
                    else -> Slot.Resolved(values[0]!!)
                }
                moneyIsBare = false
            }
            bare.size == 1 -> {
                money = VoiceMoney.toMinor(bare[0])
                    ?.let { if (bareYear) Slot.Suggested(it, SuggestReason.YEAR) else Slot.Resolved(it) }
                    ?: Slot.Unresolved
                moneyIsBare = true
            }
            bare.size > 1 -> { money = Slot.Conflict(bare.mapNotNull { VoiceMoney.toMinor(it) }.distinct()); moneyIsBare = true }
            else -> { money = Slot.Unresolved; moneyIsBare = false }
        }

        // Cues, from tokens nothing else claimed.
        var expenseCue = false
        var temporal = false
        var commands = 0
        var negative: UnsupportedReason? = null
        val odometerCuesSeen = mutableSetOf<String>()
        for (i in norms.indices) {
            val word = free(i) ?: continue
            when {
                word in Lexicon.expenseCues -> { expenseCue = true; tags += Tag(TagKind.CUE, i, i, "expense") }
                word in Lexicon.odometerCues -> { odometerCuesSeen += word; tags += Tag(TagKind.CUE, i, i, "odometer") }
                word in Lexicon.commandVerbs -> commands++
                word in Lexicon.incomeWords || (word == "got" && free(i + 1) == "back") -> {
                    negative = negative ?: UnsupportedReason.INCOME
                    tags += Tag(TagKind.NEGATIVE_CUE, i, i, "income")
                }
                word in Lexicon.temporalWords || (word == "last" && free(i + 1) in setOf("week", "month", "year")) -> {
                    temporal = true
                    tags += Tag(TagKind.TEMPORAL, i, i, word)
                }
            }
        }
        val firstWord = free(start)
        if (firstWord in Lexicon.misheardAdd &&
            (norms.getOrNull(start + 1) in Lexicon.inrMarkers || numbers.any { it.first == start + 1 })) {
            commands++
        }
        val secondWord = free(start + 1)
        val editOrQuery = firstWord in Lexicon.editOrQueryStarts ||
            (firstWord == "how" && secondWord == "much") || (firstWord == "what" && secondWord == "is") ||
            firstWord == "what's" || firstWord == "what’s" || firstWord == "whats"
        if (editOrQuery) {
            negative = UnsupportedReason.EDIT_OR_QUERY
            tags += Tag(TagKind.NEGATIVE_CUE, start, start, "edit or query")
        }
        if (negative == null && updatesExpenseToNumber(norms, ::free, numbers.map { it.first }.toSet(), entities)) {
            negative = UnsupportedReason.EDIT_OR_QUERY
        }
        if (negative == null && commands > 1) negative = UnsupportedReason.MULTI_COMMAND

        val efficiencyWords = norms.indices.any { i ->
            val word = free(i)
            word in Lexicon.efficiencyWords || (word == "per" && free(i + 1) in Lexicon.volumeUnits)
        }
        val mileageOnly = odometerCuesSeen == setOf("mileage") &&
            distances.any { it.value < BigDecimal(1000) }

        return Analysis(
            tokens = tokens,
            tags = tags.sortedBy { it.first },
            car = carSlot(norms, entities, markedStarts),
            category = categorySlot(entities.categories),
            money = money,
            moneyIsBare = moneyIsBare,
            distances = distances,
            bareNumber = bare.singleOrNull().takeIf { marked.isEmpty() && !otherCurrency },
            expenseCue = expenseCue,
            currencyMarkedMoney = marked.isNotEmpty(),
            categoryTagged = entities.categories.isNotEmpty(),
            efficiency = efficiencyWords || mileageOnly,
            negative = negative,
            temporal = temporal,
            anythingTagged = entities.cars.isNotEmpty() || entities.categories.isNotEmpty() ||
                entities.last4.isNotEmpty() || numbers.isNotEmpty() || expenseCue,
            distanceUnit = catalog.distanceUnit
        )
    }

    /** "update … to <number>" whose object is an expense or category word, e.g. "update fuel to 3000". */
    private fun updatesExpenseToNumber(norms: List<String>, free: (Int) -> String?, numberStarts: Set<Int>,
                                       entities: EntityMatcher.Result): Boolean {
        val update = norms.indices.firstOrNull { free(it) == "update" } ?: return false
        val to = (update + 1 until norms.size).firstOrNull { free(it) == "to" && it + 1 in numberStarts } ?: return false
        return (update + 1 until to).any { i ->
            free(i) in Lexicon.expenseCues || entities.categories.any { i in it.first..it.last }
        }
    }

    private fun categorySlot(candidates: List<EntityMatcher.Candidate>): Slot<String> {
        if (candidates.isEmpty()) return Slot.Unresolved
        val ids = candidates.flatMap { it.ids }.distinct()
        if (candidates.any { it.conflict } || ids.size > 1) return Slot.Conflict(ids)
        return Slot.Resolved(ids[0])
    }

    private fun carSlot(norms: List<String>, entities: EntityMatcher.Result, markedMoneyStarts: Set<Int>): Slot<String> {
        val candidates = entities.cars
        if (candidates.isEmpty()) {
            val owners = entities.last4.values.flatten().distinct()
            if (entities.archivedCars.isNotEmpty() || owners.size != 1) return Slot.Unresolved
            return Slot.Suggested(owners[0], SuggestReason.LAST4)
        }
        val ids = candidates.flatMap { it.ids }.distinct()
        if (candidates.any { it.conflict } || ids.size > 1) return Slot.Conflict(ids)
        val qualified = candidates.firstOrNull { it.byRegistration || markerQualified(norms, it, entities, markedMoneyStarts) }
        if (qualified != null) return Slot.Resolved(ids[0])
        if (candidates.any { car -> entities.archivedCars.any { it.overlaps(car) } }) return Slot.Unresolved
        val introduced = candidates.any { introducedByMarker(norms, it.first) }
        return Slot.Suggested(ids[0], if (introduced) SuggestReason.FOLLOWED_BY_WORD else SuggestReason.MARKERLESS)
    }

    private fun introducedByMarker(norms: List<String>, first: Int): Boolean {
        val previous = norms.getOrNull(first - 1) ?: return false
        if (previous in Lexicon.carMarkers) return true
        return (previous == "my" || previous == "the") && norms.getOrNull(first - 2) == "for"
    }

    /** A name resolves only after a car marker and before the end, a closed-set word, or INR money. */
    private fun markerQualified(norms: List<String>, car: EntityMatcher.Candidate,
                                entities: EntityMatcher.Result, markedMoneyStarts: Set<Int>): Boolean {
        if (!introducedByMarker(norms, car.first)) return false
        val next = car.last + 1
        if (next >= norms.size) return true
        if (next in markedMoneyStarts) return true
        if (entities.categories.any { it.first == next }) return false
        return norms[next] in Lexicon.closedSet
    }
}

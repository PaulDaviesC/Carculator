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

        fun free(i: Int): String? = norms.getOrNull(i)?.takeIf { i in claimed.indices && !claimed[i] }

        // Dates and times before amounts, so "25 December" and "5 pm" never become money.
        val dateView = norms.indices.map { free(it) }
        val dates = DateTimeParser.parse(dateView, catalog.nowEpochMs, catalog.zoneId)
        dates.spans.forEach { span ->
            claim(span.first, span.last, TagKind.TEMPORAL, span.label)
        }

        fun odometerCueBefore(first: Int): Boolean {
            // Date claiming may have consumed a connector; still honour an odometer cue two tokens back.
            val prevFree = free(first - 1)
            if (prevFree in Lexicon.odometerCues) return true
            if (prevFree in Lexicon.odometerConnectors && free(first - 2) in Lexicon.odometerCues) return true
            // After claiming dates, look at original neighbours if the connector was not a date.
            val rawPrev = norms.getOrNull(first - 1)
            if (rawPrev in Lexicon.odometerCues) return true
            return rawPrev in Lexicon.odometerConnectors && norms.getOrNull(first - 2) in Lexicon.odometerCues
        }

        // Numbers, longest first from the left, over tokens no entity or date claimed.
        val view = norms.indices.map { free(it) }
        val numbers = mutableListOf<NumberSpan>()
        var incompleteNumber = false
        var index = 0
        while (index < view.size) {
            val odometerDigits = if (odometerCueBefore(index) || nearbyOdometerCue(norms, index)) {
                NumberGrammar.digitSequenceAt(view, index)
            } else null
            val match = odometerDigits ?: NumberGrammar.matchAt(view, index)
            if (match == null) {
                if (view[index] != null && (NumberGrammar.unfinishedAfter(view, index) ||
                        view[index] in NumberGrammar.wordSet || NumberGrammar.parseSpokenDecimal(view[index]!!) != null)) {
                    // A leftover scale or number word with no complete parse: do not guess.
                    if (view[index] in setOf("thousand", "lakh", "lakhs", "lac", "lacs", "crore", "crores",
                            "hundred", "million", "k", "half", "point") ||
                        (view[index] == "a" && view.getOrNull(index + 1) in setOf("thousand", "lakh", "lac", "crore"))) {
                        incompleteNumber = true
                    }
                }
                index++
            } else {
                if (odometerDigits == null && NumberGrammar.unfinishedAfter(view, index + match.length)) {
                    incompleteNumber = true
                }
                numbers += NumberSpan(index, index + match.length - 1, match)
                index += match.length
            }
        }
        if (norms.indices.any { free(it) in Lexicon.arithmeticWords }) {
            val numericAround = numbers.size >= 2 || norms.indices.any { i ->
                free(i) in Lexicon.arithmeticWords && (numbers.any { it.last == i - 1 } || numbers.any { it.first == i + 1 })
            }
            if (numericAround) incompleteNumber = true
        }

        val carEnds = (entities.cars + entities.archivedCars).map { it.last }.toSet()
        val distances = mutableListOf<SpokenDistance>()
        val marked = mutableListOf<Pair<BigDecimal, Boolean>>()
        val bare = mutableListOf<BigDecimal>()
        var bareYear = false
        val markedStarts = mutableSetOf<Int>()
        val markers = Lexicon.currencyMarkers(catalog.currencyCode)
        val otherMoneyIndexes = mutableListOf<Int>()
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
                free(after) in Lexicon.paiseWords || (free(number.first - 1) in markers && free(after) in Lexicon.paiseWords) ->
                    claim(number.first, if (free(after) in Lexicon.paiseWords) after else number.last,
                        TagKind.NUMBER, "paise ${value.toPlainString()}")
                free(number.first - 1)?.let { Lexicon.isForeignCurrency(it, catalog.currencyCode) } == true ||
                    free(after)?.let { Lexicon.isForeignCurrency(it, catalog.currencyCode) } == true ->
                    claim(number.first, number.last, TagKind.NUMBER, "other currency")
                free(number.first - 1) in markers || free(after) in markers -> {
                    val before = free(number.first - 1) in markers
                    val following = free(after) in markers
                    marked += value to (before && following)
                    markedStarts += if (before) number.first - 1 else number.first
                    claim(if (before) number.first - 1 else number.first, if (following) after else number.last,
                        TagKind.MONEY, "${catalog.currencyCode} ${value.toPlainString()}")
                }
                number.first - 1 in carEnds && hasOtherAmount(numbers, number, carEnds) ->
                    claim(number.first, number.last, TagKind.NUMBER, "after a car name")
                number.match.plainDigits?.let { it.length == 4 && it in entities.anyLast4 } == true ->
                    claim(number.first, number.last, TagKind.NUMBER, "registration last 4")
                else -> {
                    bare += value
                    otherMoneyIndexes += number.first
                    val year = free(number.first - 1) in Lexicon.yearIntroducers &&
                        number.match.plainDigits?.let { yearDigits.matches(it) } == true
                    if (year) bareYear = true
                    claim(number.first, number.last, TagKind.MONEY,
                        "${if (year) "bare year" else "bare"} ${value.toPlainString()}")
                }
            }
        }

        // Rupees + paise: "500 rupees 50 paise" → 500.50
        val paise = combinePaise(norms, numbers, catalog.currencyCode)
        if (paise != null) {
            marked.clear()
            marked += paise to false
            bare.clear()
        }

        val unitPrice = norms.indices.any { i ->
            free(i) in Lexicon.unitPriceWords && free(i + 1) in Lexicon.volumeUnits
        } && tags.any { it.kind == TagKind.VOLUME }

        val otherCurrency = norms.indices.any { i ->
            val word = free(i) ?: return@any false
            Lexicon.isForeignCurrency(word, catalog.currencyCode)
        }
        norms.indices.filter { i -> free(i)?.let { Lexicon.isForeignCurrency(it, catalog.currencyCode) } == true }
            .forEach { claim(it, it, TagKind.CURRENCY_OTHER, norms[it]) }

        val correction = selfCorrection(norms, numbers, markers)
        var money: Slot<Long>
        var moneyIsBare: Boolean
        var correctedFrom: Long? = null
        when {
            incompleteNumber || unitPrice -> { money = Slot.Unresolved; moneyIsBare = false }
            otherCurrency -> { money = Slot.Unresolved; moneyIsBare = false }
            correction != null -> {
                money = Slot.Resolved(correction.second)
                moneyIsBare = false
                correctedFrom = correction.first
            }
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
        var commands = 0
        var negative: UnsupportedReason? = detectNegation(norms, ::free, entities)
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
            }
        }
        val firstWord = free(start)
        if (firstWord in Lexicon.misheardAdd &&
            (norms.getOrNull(start + 1) in markers || numbers.any { it.first == start + 1 })) {
            commands++
        }
        if (negative == null && updatesExpenseToNumber(norms, ::free, numbers.map { it.first }.toSet(), entities)) {
            negative = UnsupportedReason.EDIT_OR_QUERY
        }
        if (negative == null && commands > 1) negative = UnsupportedReason.MULTI_COMMAND
        if (negative != null) tags += Tag(TagKind.NEGATIVE_CUE, start, start, negative.name)

        val efficiencyWords = norms.indices.any { i ->
            val word = free(i)
            word in Lexicon.efficiencyWords || (word == "per" && free(i + 1) in Lexicon.volumeUnits)
        }
        val mileageOnly = odometerCuesSeen == setOf("mileage") &&
            distances.any { it.value < BigDecimal(1000) }

        val occurredAt: Slot<Long> = when {
            dates.epochMs != null && !dates.unresolved -> Slot.Resolved(dates.epochMs)
            else -> Slot.Unresolved
        }

        return Analysis(
            tokens = tokens,
            tags = tags.sortedBy { it.first },
            car = carSlot(norms, entities, markedStarts, catalog, start),
            category = categorySlot(entities.categories),
            money = money,
            moneyIsBare = moneyIsBare,
            distances = distances,
            bareNumber = bare.singleOrNull().takeIf { marked.isEmpty() && !otherCurrency && !incompleteNumber && !unitPrice },
            expenseCue = expenseCue,
            currencyMarkedMoney = marked.isNotEmpty(),
            categoryTagged = entities.categories.isNotEmpty(),
            efficiency = efficiencyWords || mileageOnly,
            negative = negative,
            temporal = dates.heardTemporal,
            anythingTagged = entities.cars.isNotEmpty() || entities.categories.isNotEmpty() ||
                entities.last4.isNotEmpty() || entities.fuzzyCars.isNotEmpty() || numbers.isNotEmpty() ||
                expenseCue || dates.spans.isNotEmpty(),
            distanceUnit = catalog.distanceUnit,
            occurredAt = occurredAt,
            amountIncomplete = incompleteNumber || unitPrice,
            currencyCode = catalog.currencyCode,
            correctedFrom = correctedFrom
        )
    }

    private fun nearbyOdometerCue(norms: List<String>, index: Int): Boolean {
        val window = (index - 3 until index).mapNotNull { norms.getOrNull(it) }
        return window.any { it in Lexicon.odometerCues }
    }

    private fun hasOtherAmount(numbers: List<NumberSpan>, current: NumberSpan, carEnds: Set<Int>): Boolean =
        numbers.any { it !== current && (it.first - 1) !in carEnds }

    private fun combinePaise(norms: List<String>, numbers: List<NumberSpan>, currency: String): BigDecimal? {
        if (currency.uppercase() != "INR") return null
        val paiseIndex = norms.indices.firstOrNull { norms[it] in Lexicon.paiseWords } ?: return null
        val paiseNumber = numbers.lastOrNull { it.last == paiseIndex - 1 } ?: return null
        val rupeeNumber = numbers.lastOrNull { it.last < paiseNumber.first } ?: return null
        val rupees = rupeeNumber.match.value
        val paise = paiseNumber.match.value
        if (paise < BigDecimal.ZERO || paise >= BigDecimal(100) || paise.stripTrailingZeros().scale() > 0) return null
        return rupees.add(paise.movePointLeft(2))
    }

    /** "paid 500 for fuel sorry 600" → prefer 600, keep 500 as a chip. */
    private fun selfCorrection(norms: List<String>, numbers: List<NumberSpan>, markers: Set<String>): Pair<Long, Long>? {
        if (numbers.size < 2) return null
        val cue = norms.indices.firstOrNull { norms[it] in Lexicon.correctionWords } ?: return null
        val before = numbers.lastOrNull { it.last < cue } ?: return null
        val after = numbers.firstOrNull { it.first > cue } ?: return null
        val first = VoiceMoney.toMinor(before.match.value) ?: return null
        val second = VoiceMoney.toMinor(after.match.value) ?: return null
        if (first == second) return null
        return first to second
    }

    private fun detectNegation(norms: List<String>, free: (Int) -> String?, entities: EntityMatcher.Result): UnsupportedReason? {
        for (i in norms.indices) {
            val word = free(i) ?: continue
            if (word in Lexicon.incomeWords) return UnsupportedReason.INCOME
            if (word == "got" && free(i + 1) == "back") return UnsupportedReason.INCOME
            if (word in setOf("minus", "negative") && (NumberGrammar.matchAt(norms, i + 1) != null ||
                    norms.getOrNull(i + 1)?.let { NumberGrammar.parseSpokenDecimal(it) } != null)) {
                return UnsupportedReason.EDIT_OR_QUERY
            }
            if (word in Lexicon.negationWords && word != "not") return UnsupportedReason.EDIT_OR_QUERY
            if (word == "not") {
                val next = free(i + 1)
                if (next in Lexicon.expenseCues || next in Lexicon.commandVerbs || next in setOf("pay", "spend", "buying")) {
                    return UnsupportedReason.EDIT_OR_QUERY
                }
            }
            if (word in Lexicon.editOrQueryAnywhere) {
                if (word == "change") {
                    val previous = norms.getOrNull(i - 1)
                    if (previous in setOf("oil", "tyre", "tire")) continue
                }
                // "show" inside a saved name is already claimed; free() skips claimed tokens.
                return UnsupportedReason.EDIT_OR_QUERY
            }
            if (word == "how" && free(i + 1) == "much") return UnsupportedReason.EDIT_OR_QUERY
            if (word == "what" && free(i + 1) in setOf("is", "was")) return UnsupportedReason.EDIT_OR_QUERY
            if (word in setOf("what's", "what's", "whats")) return UnsupportedReason.EDIT_OR_QUERY
        }
        for (phrase in Lexicon.negationPhrases) {
            for (i in 0..norms.size - phrase.size) {
                if (phrase.indices.all { free(i + it) == phrase[it] }) return UnsupportedReason.EDIT_OR_QUERY
            }
        }
        return null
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

    private fun carSlot(norms: List<String>, entities: EntityMatcher.Result, markedMoneyStarts: Set<Int>,
                        catalog: VoiceCatalog, start: Int): Slot<String> {
        val candidates = entities.cars
        if (candidates.isEmpty()) {
            val fuzzy = entities.fuzzyCars.flatMap { it.ids }.distinct()
            if (fuzzy.size == 1 && entities.archivedCars.isEmpty()) {
                return Slot.Suggested(fuzzy[0], SuggestReason.FUZZY)
            }
            val owners = entities.last4.values.flatten().distinct()
            if (entities.archivedCars.isNotEmpty() || owners.size != 1) {
                return soleActiveCar(norms, catalog, entities)
            }
            return Slot.Suggested(owners[0], SuggestReason.LAST4)
        }
        val ids = candidates.flatMap { it.ids }.distinct()
        if (candidates.any { it.conflict } || ids.size > 1) return Slot.Conflict(ids)
        val car = candidates.first()
        if (candidates.any { c -> entities.archivedCars.any { archived ->
                archived.overlaps(c) || archived.first == c.first
            } }) return Slot.Unresolved
        if (car.byRegistration) return Slot.Resolved(ids[0])
        if (resolvesNaturally(norms, car, entities, markedMoneyStarts, catalog, start)) {
            return Slot.Resolved(ids[0])
        }
        val introduced = candidates.any { introducedByMarker(norms, it.first) }
        return Slot.Suggested(ids[0], if (introduced) SuggestReason.FOLLOWED_BY_WORD else SuggestReason.MARKERLESS)
    }

    /** One active car and no named car: select it. Named-but-ambiguous cases stay unresolved. */
    private fun soleActiveCar(norms: List<String>, catalog: VoiceCatalog, entities: EntityMatcher.Result): Slot<String> {
        if (catalog.cars.size != 1 || entities.archivedCars.isNotEmpty() || entities.cars.isNotEmpty()) {
            return Slot.Unresolved
        }
        if (entities.fuzzyCars.isNotEmpty() || namedCarAttempt(norms, entities)) return Slot.Unresolved
        return Slot.Resolved(catalog.cars[0].id)
    }

    /** "for Etio" is a naming attempt even when it matches nothing; do not fall back to the only car. */
    private fun namedCarAttempt(norms: List<String>, entities: EntityMatcher.Result): Boolean {
        for (i in norms.indices) {
            if (norms[i] !in Lexicon.carMarkers && norms[i] != "for") continue
            var j = i + 1
            if (norms.getOrNull(j) in setOf("my", "the")) j++
            if (norms.getOrNull(j) == "car") j++
            val word = norms.getOrNull(j) ?: continue
            if (word in Lexicon.closedSet || word in Lexicon.expenseCues) continue
            if (entities.categories.any { j in it.first..it.last }) continue
            if (NumberGrammar.matchAt(norms, j) != null) continue
            if (word in Lexicon.volumeUnits || word in Lexicon.distanceUnits) continue
            return true
        }
        return false
    }

    private fun resolvesNaturally(norms: List<String>, car: EntityMatcher.Candidate,
                                  entities: EntityMatcher.Result, markedMoneyStarts: Set<Int>,
                                  catalog: VoiceCatalog, start: Int): Boolean {
        val name = catalog.cars.firstOrNull { it.id in car.ids }?.name.orEmpty()
        val risky = isRiskyName(name)
        if (!risky) {
            // Distinctive names resolve in leading position, after in/on/for, or before a category/amount/date.
            if (car.first == start || car.first == 0) return true
            if (introducedByMarker(norms, car.first)) return true
            val next = norms.getOrNull(car.last + 1)
            if (next == null || next in Lexicon.closedSet || (car.last + 1) in markedMoneyStarts) return true
            if (entities.categories.any { it.first == car.last + 1 }) return true
            if (NumberGrammar.matchAt(norms, car.last + 1) != null) return true
            // Distinctive names are unambiguous even with a trailing modifier such as "with UPI".
            return true
        }
        return markerQualified(norms, car, entities, markedMoneyStarts)
    }

    private fun isRiskyName(name: String): Boolean {
        val keys = VoiceNormalizer.nameKey(name)
        if (keys.isEmpty()) return true
        if (keys.any { it in Lexicon.commonWordCarNames }) return true
        val joined = keys.joinToString(" ")
        if (joined in Lexicon.commonWordCarNames) return true
        // Short alphabetic names are easy to hear inside ordinary speech.
        return keys.size == 1 && keys[0].length < 4 && keys[0].all { it.isLetter() }
    }

    private fun introducedByMarker(norms: List<String>, first: Int, strict: Boolean = false): Boolean {
        val previous = norms.getOrNull(first - 1) ?: return false
        val markers = if (strict) setOf("for", "of", "car") else Lexicon.carMarkers
        if (previous in markers) return true
        if ((previous == "my" || previous == "the") && norms.getOrNull(first - 2) in markers) return true
        return (previous == "my" || previous == "the") && norms.getOrNull(first - 2) == "for"
    }

    /** A risky name resolves only after a car marker and before the end, a closed-set word, or marked money. */
    private fun markerQualified(norms: List<String>, car: EntityMatcher.Candidate,
                                entities: EntityMatcher.Result, markedMoneyStarts: Set<Int>): Boolean {
        if (!introducedByMarker(norms, car.first, strict = true)) return false
        val next = car.last + 1
        if (next >= norms.size) return true
        if (next in markedMoneyStarts) return true
        if (entities.categories.any { it.first == next }) return false
        return norms[next] in Lexicon.closedSet
    }
}

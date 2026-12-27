package com.kdh.carculator.voice

import com.kdh.carculator.data.entity.Car

/** Exact car and category candidates over token windows (PRD v2, interpretation rule 2). */
object EntityMatcher {
    private const val MAX_NAME_TOKENS = 8
    private const val MAX_REGISTRATION_TOKENS = 12
    private const val MIN_REGISTRATION_KEY = 4

    enum class Kind { CAR, CATEGORY }

    data class Candidate(
        val kind: Kind,
        val first: Int,
        val last: Int,
        val ids: Set<String>,
        val byRegistration: Boolean,
        /** Overlaps a candidate of the other kind, or an equal-length candidate naming another record. */
        val conflict: Boolean = false
    ) {
        val length get() = last - first + 1
        fun overlaps(other: Candidate) = first <= other.last && other.first <= last
    }

    data class Result(
        val cars: List<Candidate>,
        val categories: List<Candidate>,
        /** Spans matching only an archived car: they suppress suggestions. */
        val archivedCars: List<Candidate>,
        /** Token index of a 4-digit number to the active cars whose registration ends with it. */
        val last4: Map<Int, Set<String>>,
        /** Every 4-digit registration ending of an **active** car: these numbers are never money. */
        val anyLast4: Set<String>,
        /** Near-miss car names, offered only as chips. */
        val fuzzyCars: List<Candidate> = emptyList()
    )

    fun match(norms: List<String>, catalog: VoiceCatalog): Result {
        val cars = resolveSameKind(carCandidates(norms, catalog.cars))
        val categoryIndex = HashMap<String, MutableSet<String>>()
        val activeNames = HashSet<String>()
        for (category in catalog.categories) {
            val key = VoiceNormalizer.nameKey(category.name).joinToString(" ")
            if (key.isEmpty()) continue
            categoryIndex.getOrPut(key) { mutableSetOf() } += category.id
            activeNames += key
        }
        val activeIds = catalog.categories.map { it.id }.toSet()
        for ((systemId, synonyms) in Lexicon.categorySynonyms) {
            if (systemId !in activeIds) continue
            for (synonym in synonyms) {
                if (synonym !in activeNames) categoryIndex.getOrPut(synonym) { mutableSetOf() } += systemId
            }
        }
        val categories = resolveSameKind(windows(norms, categoryIndex, Kind.CATEGORY))
        val crossConflicts = cars.filter { car -> categories.any { it.overlaps(car) } }.toSet() +
            categories.filter { category -> cars.any { it.overlaps(category) } }.toSet()
        val finalCars = cars.map { if (it in crossConflicts) it.copy(conflict = true) else it }
        val finalCategories = categories.map { if (it in crossConflicts) it.copy(conflict = true) else it }

        val claimed = (finalCars + finalCategories).flatMap { it.first..it.last }.toSet()
        val endings = HashMap<String, MutableSet<String>>()
        val anyLast4 = HashSet<String>()
        // Archived registrations must not swallow a matching expense amount such as "paid 1234 for fuel".
        for (car in catalog.cars) {
            val key = VoiceNormalizer.registrationKey(car.registrationNumber)
            if (key.length <= 4) continue
            val ending = key.takeLast(4)
            if (!ending.all { it.isDigit() }) continue
            anyLast4 += ending
            endings.getOrPut(ending) { mutableSetOf() } += car.id
        }
        val last4 = norms.indices.filter { it !in claimed }.mapNotNull { index ->
            endings[norms[index].replace(",", "")]?.let { index to it.toSet() }
        }.toMap()
        val archived = carCandidates(norms, catalog.archivedCars)
        val fuzzy = if (finalCars.isEmpty()) fuzzyCarCandidates(norms, catalog.cars, claimed) else emptyList()
        return Result(finalCars, finalCategories, archived, last4, anyLast4, fuzzy)
    }

    /**
     * Damerau-Levenshtein distance ≤ 1, or a silent-h phonetic fold (`Ethios` → `Etios`),
     * against active car names of at least 5 characters. Never resolves; chips only.
     */
    private fun fuzzyCarCandidates(norms: List<String>, cars: List<Car>, claimed: Set<Int>): List<Candidate> {
        val names = cars.mapNotNull { car ->
            val key = car.name?.let { VoiceNormalizer.nameKey(it).joinToString(" ") }.orEmpty()
            if (key.length >= 5) car.id to key else null
        }
        if (names.isEmpty()) return emptyList()
        val found = mutableListOf<Candidate>()
        for (start in norms.indices) {
            if (start in claimed) continue
            for (end in start until minOf(norms.size, start + MAX_NAME_TOKENS)) {
                if ((start..end).any { it in claimed }) break
                val window = norms.subList(start, end + 1).joinToString(" ")
                if (window.length < 5) continue
                val hits = names.filter { (_, name) -> nearMiss(window, name) }.map { it.first }.toSet()
                if (hits.size == 1) found += Candidate(Kind.CAR, start, end, hits, byRegistration = false)
                if (hits.size > 1) return emptyList()
            }
        }
        val ids = found.flatMap { it.ids }.distinct()
        if (ids.size != 1) return emptyList()
        return found.filter { it.ids == setOf(ids[0]) }.take(1)
    }

    private fun nearMiss(spoken: String, name: String): Boolean {
        if (spoken == name) return false
        if (damerau(spoken, name) == 1) return true
        val foldSpoken = spoken.replace("h", "")
        val foldName = name.replace("h", "")
        return foldSpoken == foldName && spoken != name
    }

    /** Damerau-Levenshtein distance, capped at 2 for speed. */
    internal fun damerau(a: String, b: String): Int {
        if (a == b) return 0
        if (kotlin.math.abs(a.length - b.length) > 1) return 2
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[i][j] = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    dp[i][j] = minOf(dp[i][j], dp[i - 2][j - 2] + 1)
                }
            }
        }
        return dp[a.length][b.length]
    }

    private fun carCandidates(norms: List<String>, cars: List<Car>): List<Candidate> {
        val names = HashMap<String, MutableSet<String>>()
        val registrations = HashMap<String, MutableSet<String>>()
        for (car in cars) {
            val name = car.name?.let { VoiceNormalizer.nameKey(it).joinToString(" ") }.orEmpty()
            if (name.isNotEmpty()) names.getOrPut(name) { mutableSetOf() } += car.id
            val registration = VoiceNormalizer.registrationKey(car.registrationNumber)
            if (registration.length >= MIN_REGISTRATION_KEY) {
                registrations.getOrPut(registration) { mutableSetOf() } += car.id
            }
        }
        val byName = windows(norms, names, Kind.CAR)
        val byRegistration = mutableListOf<Candidate>()
        val longest = registrations.keys.maxOfOrNull { it.length } ?: 0
        for (start in norms.indices) {
            val joined = StringBuilder()
            for (end in start until minOf(norms.size, start + MAX_REGISTRATION_TOKENS)) {
                joined.append(VoiceNormalizer.registrationKey(norms[end]))
                if (joined.length > longest) break
                registrations[joined.toString()]?.let {
                    byRegistration += Candidate(Kind.CAR, start, end, it.toSet(), byRegistration = true)
                }
            }
        }
        // The same span found by name and by registration is one candidate.
        return (byName + byRegistration).groupBy { it.first to it.last }.map { (_, group) ->
            Candidate(Kind.CAR, group[0].first, group[0].last, group.flatMap { it.ids }.toSet(),
                byRegistration = group.any { it.byRegistration })
        }
    }

    private fun windows(norms: List<String>, index: Map<String, Set<String>>, kind: Kind): List<Candidate> {
        if (index.isEmpty()) return emptyList()
        val maxTokens = minOf(MAX_NAME_TOKENS, index.keys.maxOf { it.count { c -> c == ' ' } + 1 })
        val found = mutableListOf<Candidate>()
        for (start in norms.indices) {
            for (end in start until minOf(norms.size, start + maxTokens)) {
                index[norms.subList(start, end + 1).joinToString(" ")]?.let {
                    found += Candidate(kind, start, end, it.toSet(), byRegistration = false)
                }
            }
        }
        return found
    }

    /** Longest match wins; equal-length overlaps naming different records become one conflicting candidate. */
    private fun resolveSameKind(candidates: List<Candidate>): List<Candidate> {
        val kept = mutableListOf<Candidate>()
        for (candidate in candidates.sortedWith(compareByDescending<Candidate> { it.length }.thenBy { it.first })) {
            val overlapping = kept.withIndex().filter { it.value.overlaps(candidate) }
            if (overlapping.isEmpty()) {
                kept += candidate.copy(conflict = candidate.conflict || candidate.ids.size > 1)
                continue
            }
            for ((index, other) in overlapping) {
                if (other.length == candidate.length && (other.first != candidate.first || other.ids != candidate.ids)) {
                    kept[index] = other.copy(ids = other.ids + candidate.ids, conflict = true)
                }
            }
        }
        return kept.sortedBy { it.first }
    }
}

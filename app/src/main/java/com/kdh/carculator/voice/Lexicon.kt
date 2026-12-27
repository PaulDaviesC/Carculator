package com.kdh.carculator.voice

import com.kdh.carculator.data.DistanceUnit

/** Every word list the interpreter uses, in one place (PRD v2 "Interpretation rules"). */
object Lexicon {
    val inrMarkers = setOf("₹", "rs", "rupee", "rupees", "inr")
    val otherCurrency = setOf("$", "dollar", "dollars", "bucks", "usd", "euro", "euros", "eur",
        "£", "pound", "pounds", "gbp")
    /** A bare 19xx/20xx number straight after one of these may be a year: an amount chip only. */
    val yearIntroducers = setOf("for", "in", "of")

    val distanceUnits = mapOf(
        "km" to DistanceUnit.KM, "kms" to DistanceUnit.KM, "k.m" to DistanceUnit.KM,
        "kilometer" to DistanceUnit.KM, "kilometers" to DistanceUnit.KM,
        "kilometre" to DistanceUnit.KM, "kilometres" to DistanceUnit.KM,
        "mile" to DistanceUnit.MILE, "miles" to DistanceUnit.MILE
    )
    val volumeUnits = setOf("l", "litre", "litres", "liter", "liters", "ltr", "ltrs")

    /** Words that make a following number a distance in the app's unit. */
    val odometerCues = setOf("odometer", "mileage", "reading")
    /** At most one of these may sit between an odometer cue and its number. */
    val odometerConnectors = setOf("at", "is", "to", "of", "now")

    val expenseCues = setOf("spent", "paid", "cost", "costs", "expense", "expenses", "bill")
    val commandVerbs = setOf("add", "update")
    /** First-position mishearings of "add" (only before an amount). */
    val misheardAdd = setOf("at", "ad", "and")

    /** Edit, delete or query verbs — unsupported anywhere in the sentence. */
    val editOrQueryStarts = setOf("edit", "change", "delete", "remove", "undo", "correct", "cancel", "show")
    val editOrQueryAnywhere = editOrQueryStarts
    val incomeWords = setOf("refund", "refunded", "received")
    val efficiencyWords = setOf("kmpl", "km/l", "average", "mpg")
    val negationWords = setOf("don't", "dont", "didn't", "didnt", "doesn't", "doesnt", "never",
        "cannot", "can't", "cant", "won't", "wont", "not")
    val negationPhrases = listOf(listOf("do", "not"), listOf("did", "not"), listOf("does", "not"),
        listOf("will", "not"), listOf("can", "not"))
    val correctionWords = setOf("sorry", "actually", "wait", "rather", "instead", "no")
    val arithmeticWords = setOf("plus", "minus", "times", "multiplied", "divided", "+", "x", "*")
    val paiseWords = setOf("paise", "paisa", "pesa")
    val unitPriceWords = setOf("per")

    val temporalWords = setOf("yesterday", "tomorrow", "today", "ago", "january", "february", "march", "april", "may",
        "june", "july", "august", "september", "october", "november", "december", "monday", "tuesday",
        "wednesday", "thursday", "friday", "saturday", "sunday")

    /** Words that may follow a car name without demoting it to a suggestion (PRD v2 fill rule). */
    val closedSet = setOf("a", "an", "the", "my", "car", "please", "just", "only", "thanks", "thank", "you",
        "for", "of", "as", "to", "at", "on", "in", "and", "is", "now", "cost", "expense", "spent", "paid",
        "add", "update", "odometer", "reading", "mileage", "today", "with", "upi") + temporalWords

    /** Words directly before a car name that introduce it. `my`/`the` count only after `for`. */
    val carMarkers = setOf("for", "of", "car", "in", "on")

    /**
     * Car names that are ordinary English words. These keep the stricter marker + closed-set rule
     * so "parking in the city" never selects a car named City.
     */
    val commonWordCarNames = setOf("city", "venue", "swift", "polo", "beat", "pulse", "jazz", "focus",
        "edge", "spark", "bolt", "leaf", "note", "march", "sunny", "star", "cross", "grand")

    /** Synonyms keyed by stable system category IDs. Words with more than one meaning are left out. */
    val categorySynonyms: Map<String, List<String>> = mapOf(
        "SYSTEM:FUEL" to listOf("petrol", "diesel", "cng", "refuel", "refuelling", "refueling"),
        "SYSTEM:SERVICE" to listOf("servicing", "oil change"),
        "SYSTEM:TOLLS" to listOf("toll", "fastag", "fast tag"),
        "SYSTEM:CLEANING" to listOf("wash", "car wash"),
        "SYSTEM:TAX" to listOf("road tax")
    )

    fun currencyMarkers(code: String): Set<String> = when (code.uppercase()) {
        "INR" -> inrMarkers
        "USD" -> setOf("$", "dollar", "dollars", "usd", "buck", "bucks")
        "EUR" -> setOf("€", "euro", "euros", "eur")
        "GBP" -> setOf("£", "pound", "pounds", "gbp")
        else -> setOf(code.lowercase())
    }

    fun knownCurrencyMarkers(): Set<String> =
        inrMarkers + otherCurrency + setOf("€", "buck", "£") + setOf("usd", "eur", "gbp", "inr")

    fun isForeignCurrency(word: String, configured: String): Boolean {
        if (word !in knownCurrencyMarkers() && word !in otherCurrency) return false
        return word !in currencyMarkers(configured)
    }
}

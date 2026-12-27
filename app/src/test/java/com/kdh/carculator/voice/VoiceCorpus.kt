package com.kdh.carculator.voice

import com.kdh.carculator.data.CategoryKind
import com.kdh.carculator.data.DistanceUnit
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.data.entity.ExpenseCategory
import java.math.BigDecimal

/** Expected outcome for one field: a prefilled value, a chip, or nothing (unresolved or conflict). */
sealed interface Expect<out T> {
    data class Value<T>(val value: T) : Expect<T>
    data class Chip<T>(val value: T) : Expect<T>
    data object Empty : Expect<Nothing>
}

data class CorpusCase(
    val text: String,
    val route: Route,
    val car: Expect<String> = Expect.Empty,
    val amount: Expect<Long> = Expect.Empty,
    val category: Expect<String> = Expect.Empty,
    val distance: Expect<SpokenDistance> = Expect.Empty,
    val notices: Set<Notice> = emptySet()
)

/**
 * Evaluation corpus (PRD v2 "Evaluation gate"). The fixture has cars with digits in their names and
 * registrations, cars named after common words, two cars sharing their last 4 digits, an archived car,
 * a user category and a deleted one. Every case states its route and each field's outcome.
 */
object VoiceCorpus {
    private fun car(id: String, registration: String, name: String, archived: Boolean = false) =
        Car(id, registration, name, 1, if (archived) 2 else null)

    val cars = listOf(
        car("etios", "KA-01 AB 1234", "Etios"),
        car("city", "KA 05 NC 9392", "City"),
        car("venue", "MH 12 XY 9392", "Venue"),
        car("swift", "DL 3C AB 7777", "Swift"),
        car("xuv", "TN 09 ZZ 4321", "XUV"),
        car("alto", "KA 02 MM 5555", "Alto 800"),
        car("i20", "KA 03 PP 6666", "i20"),
        car("zen", "KA 04 QQ 8888", "Zen", archived = true)
    )

    val categories = listOf("FUEL" to "Fuel", "INSURANCE" to "Insurance", "SERVICE" to "Service",
        "REPAIR" to "Repair", "BODY_PAINT" to "Body & Paint", "TAX" to "Tax", "TOLLS" to "Tolls",
        "DOWN_PAYMENT" to "Down payment", "EMI" to "EMI", "ACCESSORIES" to "Accessories",
        "CLEANING" to "Cleaning").map { (id, name) -> ExpenseCategory("SYSTEM:$id", name, CategoryKind.SYSTEM, createdAtEpochMs = 1) } +
        ExpenseCategory("parking", "Parking", CategoryKind.USER, createdAtEpochMs = 1) +
        ExpenseCategory("tyres", "Tyres", CategoryKind.USER, isDeleted = true, createdAtEpochMs = 1)

    val catalog = VoiceCatalog.of(cars, categories, DistanceUnit.KM)

    private val expense = Route.Intent(IntentId.ADD_EXPENSE)
    private val odometer = Route.Intent(IntentId.ADD_ODOMETER_READING)
    private val choose = Route.Choose(listOf(IntentId.ADD_EXPENSE, IntentId.ADD_ODOMETER_READING))
    private fun unsupported(reason: UnsupportedReason) = Route.Unsupported(reason)
    private fun km(value: String, spoken: Boolean = true) = SpokenDistance(BigDecimal(value), DistanceUnit.KM, spoken)
    private fun <T> v(value: T) = Expect.Value(value)
    private fun <T> chip(value: T) = Expect.Chip(value)
    private const val FUEL = "SYSTEM:FUEL"

    val cases = listOf(
        // The two phrases that failed on the requester's phone, and v1's examples.
        CorpusCase("Add 5,000 as a cost of fuel for the car Etios", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase("rupees 5,000 as cost of fuel for Etios", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase("Please add rupees 5000 as cost of fuel for Etios", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase("add 5000 as fuel cost for Etios", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase("Please, add ₹5,000 as cost of fuel for Etios.", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase(" add 5000 has cost of fuel for Etios", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase("at 5000 as cost of fuel for Etios", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase("5000 fuel for Etios", expense, v("etios"), v(500000L), v(FUEL)),
        // Reversed v1 rule: unstructured phrasing may now prefill; the car without a marker is a chip.
        // Distinctive trailing car names now resolve; common-word names still chip.
        CorpusCase("Please just put 5000 fuel Etios", expense, v("etios"), v(500000L), v(FUEL)),
        // Amount forms.
        CorpusCase("add 5k petrol for Etios", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase("add 5 thousand for diesel for Etios", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase("add 1.5 lakh as insurance for Etios", expense, v("etios"), v(15000000L), v("SYSTEM:INSURANCE")),
        CorpusCase("add fifteen hundred for toll for Etios", expense, v("etios"), v(150000L), v("SYSTEM:TOLLS")),
        CorpusCase("fuel 5,000/- for Etios", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase("add five thousand rupees for service of Swift", expense, v("swift"), v(500000L), v("SYSTEM:SERVICE")),
        CorpusCase("add 5000 and 2000 for fuel", expense, amount = Expect.Empty, category = v(FUEL)),
        // Cars named after common words, and the car-marker rule.
        CorpusCase("Rs.500 parking for city", expense, v("city"), v(50000L), v("parking")),
        CorpusCase("paid 300 parking in the city", expense, chip("city"), v(30000L), v("parking")),
        CorpusCase("300 for city parking", expense, chip("city"), v(30000L), v("parking")),
        CorpusCase("300 for city toll", expense, chip("city"), v(30000L), v("SYSTEM:TOLLS")),
        CorpusCase("add 5000 for Etios fuel", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase("add 5000 for my Etios car", choose, v("etios"), chip(500000L),
            distance = chip(km("5000", spoken = false))),
        CorpusCase("fuel for Etios 5000", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase("fuel for Etios 5000 rupees", expense, v("etios"), v(500000L), v(FUEL)),
        CorpusCase("add 5000 as fuel cost for Etio", expense, Expect.Empty, v(500000L), v(FUEL)),
        CorpusCase("add 5000 for Zen fuel", expense, Expect.Empty, v(500000L), v(FUEL)),
        // Registrations and their last 4 digits.
        CorpusCase("add 5000 fuel for KA 05 NC 9392", expense, v("city"), v(500000L), v(FUEL)),
        CorpusCase("add 5000 fuel for ka05nc9392", expense, v("city"), v(500000L), v(FUEL)),
        CorpusCase("add 5000 fuel for 9392", expense, Expect.Empty, v(500000L), v(FUEL)),
        CorpusCase("add 5000 fuel for 1234", expense, chip("etios"), v(500000L), v(FUEL)),
        // Google's en-IN transcripts group 4-digit numbers; the comma doesn't make them money.
        CorpusCase("fuel for 1,234", expense, chip("etios"), Expect.Empty, v(FUEL)),
        CorpusCase("add 2,000 fuel for 1,234", expense, chip("etios"), v(200000L), v(FUEL)),
        CorpusCase("add 5000 fuel for 9,392", expense, Expect.Empty, v(500000L), v(FUEL)),
        // Digits in names; litres.
        CorpusCase("fuel 2000 for XUV 700", expense, chip("xuv"), v(200000L), v(FUEL)),
        CorpusCase("service 4000 for Alto 800", expense, v("alto"), v(400000L), v("SYSTEM:SERVICE")),
        CorpusCase("fuel 2000 for i20", expense, v("i20"), v(200000L), v(FUEL)),
        CorpusCase("paid 2000 rupees for 20 litres petrol for Swift", expense, v("swift"), v(200000L), v(FUEL)),
        // Synonyms, names with "&", and words that are not commands.
        CorpusCase("oil change 3500 for Swift", expense, v("swift"), v(350000L), v("SYSTEM:SERVICE")),
        CorpusCase("tyre change 6000 for Swift", choose, v("swift"), chip(600000L),
            distance = chip(km("6000", spoken = false))),
        CorpusCase("Add 2500 for Body & Paint for Swift", expense, v("swift"), v(250000L), v("SYSTEM:BODY_PAINT")),
        CorpusCase("add 2500 for body and paint for Swift", expense, v("swift"), v(250000L), v("SYSTEM:BODY_PAINT")),
        CorpusCase("add 2,500 for car wash for Swift", expense, v("swift"), v(250000L), v("SYSTEM:CLEANING")),
        CorpusCase("add 900 road tax for Swift", expense, v("swift"), v(90000L), v("SYSTEM:TAX")),
        // Years (requester decision, 11 December 2026): 19xx/20xx straight after for/in/of is only a chip.
        CorpusCase("add insurance for 2025 for Etios", expense, v("etios"), chip(202500L), v("SYSTEM:INSURANCE")),
        CorpusCase("insurance for 2,025 for Etios", expense, v("etios"), chip(202500L), v("SYSTEM:INSURANCE")),
        CorpusCase("road tax in 2024 for Swift", expense, v("swift"), chip(202400L), v("SYSTEM:TAX")),
        CorpusCase("insurance of 1999 for Venue", expense, v("venue"), chip(199900L), v("SYSTEM:INSURANCE")),
        CorpusCase("add for 2024 for my Etios car", choose, v("etios"), chip(202400L),
            distance = chip(km("2024", spoken = false))),
        // Unchanged: not straight after for/in/of, an INR marker, outside 1900–2099, or a distance.
        CorpusCase("fuel 2000 for Etios", expense, v("etios"), v(200000L), v(FUEL)),
        CorpusCase("fuel for 2000 rupees for Etios", expense, v("etios"), v(200000L), v(FUEL)),
        CorpusCase("insurance for ₹2025 for Etios", expense, v("etios"), v(202500L), v("SYSTEM:INSURANCE")),
        CorpusCase("fuel for 1500 for Etios", expense, v("etios"), v(150000L), v(FUEL)),
        CorpusCase("fuel for 2100 for Etios", expense, v("etios"), v(210000L), v(FUEL)),
        CorpusCase("fuel for 2k for Etios", expense, v("etios"), v(200000L), v(FUEL)),
        CorpusCase("odometer reading for Etios is 2024 km", odometer, v("etios"), distance = v(km("2024"))),
        CorpusCase("odometer of 2024 for Etios", odometer, v("etios"), distance = v(km("2024", spoken = false))),
        // Other currencies leave the amount empty.
        CorpusCase("add 50 dollars fuel for Etios", expense, v("etios"), Expect.Empty, v(FUEL)),
        CorpusCase("paid 500 bucks for parking", expense, amount = Expect.Empty, category = v("parking")),
        // Unsupported.
        CorpusCase("refund of 500 for fuel", unsupported(UnsupportedReason.INCOME)),
        CorpusCase("received 2000 from insurance", unsupported(UnsupportedReason.INCOME)),
        CorpusCase("got back 2000 for fuel", unsupported(UnsupportedReason.INCOME)),
        CorpusCase("delete the fuel expense", unsupported(UnsupportedReason.EDIT_OR_QUERY)),
        CorpusCase("how much did I spend on fuel", unsupported(UnsupportedReason.EDIT_OR_QUERY)),
        CorpusCase("what is my fuel cost", unsupported(UnsupportedReason.EDIT_OR_QUERY)),
        CorpusCase("update fuel to 3000", unsupported(UnsupportedReason.EDIT_OR_QUERY)),
        CorpusCase("add 5000 fuel for Etios and add 200 toll for City", unsupported(UnsupportedReason.MULTI_COMMAND)),
        CorpusCase("hello there", unsupported(UnsupportedReason.NOTHING_FOUND)),
        CorpusCase("", unsupported(UnsupportedReason.NOTHING_FOUND)),
        // Spoken dates are applied; unreadable temporal words still warn.
        CorpusCase("add 5000 as fuel cost for Etios yesterday", expense, v("etios"), v(500000L), v(FUEL),
            notices = setOf(Notice.DATE_APPLIED)),
        CorpusCase("add ₹5000 fuel for Venue on 12 March", expense, v("venue"), v(500000L), v(FUEL),
            notices = setOf(Notice.DATE_APPLIED)),
        // Odometer readings.
        CorpusCase("update mileage at 45,000 kilometer for Etios", odometer, v("etios"), distance = v(km("45000"))),
        CorpusCase("odometer 45000 for Etios", odometer, v("etios"), distance = v(km("45000", spoken = false))),
        CorpusCase("mileage 45,000 for Etios", odometer, v("etios"), distance = v(km("45000", spoken = false))),
        CorpusCase("update odometer to 45,000 km for Etios", odometer, v("etios"), distance = v(km("45000"))),
        CorpusCase("odometer 1.2 lakh km for City", odometer, v("city"), distance = v(km("120000"))),
        CorpusCase("odometer reading 4,50,000 km for Etios", odometer, v("etios"), distance = v(km("450000"))),
        CorpusCase("500 km trip in Etios", odometer, v("etios"), distance = v(km("500"))),
        // Fuel efficiency is not an odometer reading.
        CorpusCase("mileage is 18 km", unsupported(UnsupportedReason.FUEL_EFFICIENCY)),
        CorpusCase("mileage 18", unsupported(UnsupportedReason.FUEL_EFFICIENCY)),
        CorpusCase("my Etios gives 18 kmpl", unsupported(UnsupportedReason.FUEL_EFFICIENCY)),
        CorpusCase("average 15 km per litre", unsupported(UnsupportedReason.FUEL_EFFICIENCY)),
        // Compound speech: one record, never the expense's odometer field.
        CorpusCase("fuel 3000 rupees for Etios odometer 45000", expense, v("etios"), v(300000L), v(FUEL),
            distance = v(km("45000", spoken = false)), notices = setOf(Notice.DISTANCE_NOT_SAVED)),
        CorpusCase("₹500 for Etios odometer 45000", choose, v("etios"), v(50000L),
            distance = v(km("45000", spoken = false)))
    )

    /** Noisy variants of one expense sentence; each must prefill Etios, INR 5,000.00 and Fuel. */
    fun expenseVariants(): List<String> {
        val verbs = listOf("add", "Add", "Please add", "Please, add", "at", "ad", "and")
        val amounts = listOf("5000", "5,000", "₹5,000", "₹ 5000", "Rs. 5,000", "Rs.5000", "rupees 5000",
            "5000 rupees", "INR 5000", "5k", "5 thousand", "five thousand")
        val links = listOf("as cost of fuel", "has cost of fuel", "as a cost of fuel", "as fuel cost", "for fuel")
        val cars = listOf("Etios", "the car Etios", "my Etios", "the Etios", "KA 01 AB 1234")
        val ends = listOf("", ".", "!")
        return verbs.flatMap { verb -> amounts.flatMap { amount -> links.flatMap { link -> cars.flatMap { car ->
            ends.map { end -> "$verb $amount $link for $car$end".replaceFirst(" for ", " for ") }
        } } } }
    }
}

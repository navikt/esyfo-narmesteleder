package no.nav.syfo

import java.time.LocalDate
import kotlin.random.Random

/**
 * Seeded generator for synthetic test data, so a given seed always gives the same values.
 * One instance never gives the same fnr, D-nummer or orgnummer twice, so separately generated persons and organizations always differ.
 */
class TestDataFaker(seed: Long) {
    private val random = Random(seed)
    private val issuedIdentifiers = mutableSetOf<String>()

    /** Synthetic fødselsnummer: 80 is added to the month, as Skatteetaten does, so it never matches a real person. */
    fun fnr(): String = uniqueIdentifier { syntheticIdent(dayOffset = 0) }

    /** Synthetic D-nummer: 40 is added to the day, and 80 to the month. */
    fun dnummer(): String = uniqueIdentifier { syntheticIdent(dayOffset = 40) }

    /** Gives [count] fnr, for a test with several persons. */
    fun distinctFnrs(count: Int): List<String> = List(count) { fnr() }

    /** Synthetic orgnummer: it starts with 2 or 3, as in Brønnøysundregistrene's test data, so it never matches a real organization. */
    fun orgnummer(): String = uniqueIdentifier { "${random.nextInt(2, 4)}${randomDigits(8)}" }

    fun mobilnummer(): String = "4${randomDigits(7)}"

    fun email(): String = "test+${randomDigits(5)}@example.com"

    fun firstName(): String = FIRST_NAMES.random(random)

    fun middleName(): String? = MIDDLE_NAMES.random(random)

    fun lastName(): String = LAST_NAMES.random(random)

    fun birthday(): LocalDate = LocalDate.of(1960, 1, 1).plusDays(random.nextLong(0, 365L * 45))

    private fun uniqueIdentifier(generate: () -> String): String = generateSequence(generate).first(issuedIdentifiers::add)

    private fun syntheticIdent(dayOffset: Int): String {
        val date = birthday()
        val datePart = "%02d%02d%02d".format(date.dayOfMonth + dayOffset, date.monthValue + SYNTHETIC_MONTH_OFFSET, date.year % 100)
        return datePart + randomDigits(5)
    }

    private fun randomDigits(length: Int): String = (1..length).joinToString("") { random.nextInt(10).toString() }

    private companion object {
        const val SYNTHETIC_MONTH_OFFSET = 80
        val FIRST_NAMES = listOf("Kari", "Ola", "Ingrid", "Per", "Sigrid", "Lars", "Astrid", "Knut", "Liv", "Jon")
        val MIDDLE_NAMES = listOf(null, null, "Marie", "Andre", "Elise", "Johan")
        val LAST_NAMES = listOf("Nordmann", "Hansen", "Johansen", "Olsen", "Larsen", "Berg", "Haugen", "Dahl")
    }
}

val faker = TestDataFaker(seed = 760)

/**
 * Ident with ordinary birth date digits, for tests that read the birth date. The first control digit is wrong under
 * today's rule, and the second control digit is wrong under both today's and the 2032 rule, so the ident never
 * matches a real person.
 * For fødselsnumre and D-numre assigned from 2032, Skatteetaten accepts up to four first control digits, but still
 * only one second control digit, calculated as before:
 * https://skatteetaten.github.io/folkeregisteret-api-dokumentasjon/nytt-fodselsnummer-fra-2032/
 */
fun identWithInvalidControlDigit(birthDigits: String, individnummer: String): String {
    val digits = birthDigits + individnummer
    val withFirst = digits + invalidControlDigit(digits, FIRST_CONTROL_DIGIT_WEIGHTS)
    return withFirst + invalidControlDigit(withFirst, SECOND_CONTROL_DIGIT_WEIGHTS)
}

private fun invalidControlDigit(digits: String, weights: List<Int>): Int {
    val weightedSum = digits.map(Char::digitToInt).zip(weights, Int::times).sum()
    val validControlDigit = (11 - weightedSum % 11) % 11
    return if (validControlDigit == 10) 0 else (validControlDigit + 1) % 10
}

private val FIRST_CONTROL_DIGIT_WEIGHTS = listOf(3, 7, 6, 1, 8, 9, 4, 5, 2)
private val SECOND_CONTROL_DIGIT_WEIGHTS = listOf(5, 4, 3, 2, 7, 6, 5, 4, 3, 2)

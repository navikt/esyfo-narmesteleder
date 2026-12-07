package no.nav.syfo.narmestelederbehov.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import java.time.DateTimeException
import java.time.LocalDate

private const val D_NUMMER_DAY_OFFSET = 40

/**
 * Reads the birth date from a fødselsnummer or a D-nummer (day + 40). The century comes from the individnummer.
 * Gives null for other idents, such as H-nummer and synthetic test idents, and when the digits are not a date.
 */
internal fun birthDateFromIdent(ident: String): LocalDate? {
    if (!PersonalIdentificationNumber.isValid(ident)) return null
    val dayDigits = ident.substring(0, 2).toInt()
    val day = if (dayDigits > D_NUMMER_DAY_OFFSET) dayDigits - D_NUMMER_DAY_OFFSET else dayDigits
    val month = ident.substring(2, 4).toInt()
    val yearInCentury = ident.substring(4, 6).toInt()
    val century = century(individnummer = ident.substring(6, 9).toInt(), yearInCentury) ?: return null
    return try {
        LocalDate.of(century + yearInCentury, month, day)
    } catch (_: DateTimeException) {
        null
    }
}

private fun century(individnummer: Int, yearInCentury: Int): Int? = when {
    individnummer in 0..499 -> 1900
    individnummer in 500..749 && yearInCentury in 54..99 -> 1800
    individnummer in 500..999 && yearInCentury in 0..39 -> 2000
    individnummer in 900..999 && yearInCentury in 40..99 -> 1900
    else -> null
}

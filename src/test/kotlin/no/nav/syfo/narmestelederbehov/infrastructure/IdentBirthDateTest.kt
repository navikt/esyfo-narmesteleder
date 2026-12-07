package no.nav.syfo.narmestelederbehov.infrastructure

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.identWithInvalidControlDigit
import java.time.LocalDate

class IdentBirthDateTest :
    FunSpec({
        listOf(
            Triple("1900s for individnummer 000–499", identWithInvalidControlDigit("150385", "123"), LocalDate.of(1985, 3, 15)),
            Triple("1800s for individnummer 500–749 and year 54–99", identWithInvalidControlDigit("150385", "600"), LocalDate.of(1885, 3, 15)),
            Triple("2000s for individnummer 500–999 and year 00–39", identWithInvalidControlDigit("150305", "800"), LocalDate.of(2005, 3, 15)),
            Triple("1900s for individnummer 900–999 and year 40–99", identWithInvalidControlDigit("150385", "950"), LocalDate.of(1985, 3, 15)),
            Triple("29 February in a leap year", identWithInvalidControlDigit("290284", "135"), LocalDate.of(1984, 2, 29)),
            Triple("a D-nummer, with 40 subtracted from the day", identWithInvalidControlDigit("550385", "123"), LocalDate.of(1985, 3, 15)),
        ).forEach { (case, ident, expected) ->
            test("reads the birth date: $case") {
                birthDateFromIdent(ident) shouldBe expected
            }
        }

        listOf(
            "individnummer 750–899 with year 40–99 has no century" to identWithInvalidControlDigit("150385", "800"),
            "an H-nummer or a Dolly test ident has 40 added to the month" to identWithInvalidControlDigit("154385", "123"),
            "a Tenor test ident has 80 added to the month" to identWithInvalidControlDigit("158385", "123"),
            "the digits are not a date" to identWithInvalidControlDigit("310285", "123"),
            "the ident is not eleven digits" to "1503851",
        ).forEach { (case, ident) ->
            test("gives no birth date when $case") {
                birthDateFromIdent(ident) shouldBe null
            }
        }
    })

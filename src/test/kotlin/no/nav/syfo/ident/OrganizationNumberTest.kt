package no.nav.syfo.ident

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.faker

class OrganizationNumberTest :
    FunSpec({
        test("accepts exactly 9 digits") {
            val orgnummer = faker.orgnummer()
            OrganizationNumber.isValid(orgnummer) shouldBe true
            OrganizationNumber(orgnummer).value shouldBe orgnummer
        }

        mapOf(
            "empty" to "",
            "too short" to "12345678",
            "too long" to "1234567890",
            "letters" to "12345678a",
            "arabic-indic digit" to "12345678٩",
            "fullwidth digits" to "１２３４５６７８９",
            "whitespace" to "1234 6789",
            "surrounding whitespace" to " ${faker.orgnummer()}",
        ).forEach { (case, value) ->
            test("rejects $case") {
                OrganizationNumber.isValid(value) shouldBe false
                shouldThrow<IllegalArgumentException> { OrganizationNumber(value) }.message shouldBe
                    "OrganizationNumber must be exactly 9 digits"
            }
        }
    })

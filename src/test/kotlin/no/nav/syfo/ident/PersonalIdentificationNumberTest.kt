package no.nav.syfo.ident

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.faker

class PersonalIdentificationNumberTest :
    FunSpec({
        test("accepts exactly 11 digits") {
            val fnr = faker.fnr()
            PersonalIdentificationNumber.isValid(fnr) shouldBe true
            PersonalIdentificationNumber(fnr).value shouldBe fnr
        }

        test("accepts a D-number") {
            val dnummer = faker.dnummer()
            PersonalIdentificationNumber(dnummer).value shouldBe dnummer
        }

        mapOf(
            "empty" to "",
            "too short" to "1234567890",
            "too long" to "123456789012",
            "letters" to "1234567890a",
            "arabic-indic digit" to "1234567890٩",
            "fullwidth digits" to "１２３４５６７８９０１",
            "whitespace" to "12345 78901",
            "surrounding whitespace" to " ${faker.fnr()}",
        ).forEach { (case, value) ->
            test("rejects $case") {
                PersonalIdentificationNumber.isValid(value) shouldBe false
                shouldThrow<IllegalArgumentException> { PersonalIdentificationNumber(value) }.message shouldBe
                    "PersonalIdentificationNumber must be exactly 11 digits"
            }
        }
    })

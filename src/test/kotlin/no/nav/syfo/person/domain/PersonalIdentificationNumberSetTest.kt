package no.nav.syfo.person.domain

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet.Resolution
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet.UnresolvedReason

class PersonalIdentificationNumberSetTest :
    FunSpec({
        val current = RegisteredIdentifier(faker.fnr(), historical = false)
        val dNumber = RegisteredIdentifier(faker.dnummer(), historical = true)
        val oldNumber = RegisteredIdentifier(faker.fnr(), historical = true)

        fun pin(value: String) = PersonalIdentificationNumber(value)

        test("one current and two historical identifiers resolve in any order") {
            listOf(
                listOf(dNumber, oldNumber, current),
                listOf(current, oldNumber, dNumber),
                listOf(oldNumber, current, dNumber),
            ).forEach { identifiers ->
                val set = PersonalIdentificationNumberSet.resolve(identifiers).shouldBeInstanceOf<Resolution.Resolved>().set
                set.current shouldBe pin(current.value)
                set.historical shouldBe setOf(pin(dNumber.value), pin(oldNumber.value))
            }
        }

        test("repeated identifiers are kept once and the current one is not historical") {
            val resolution = PersonalIdentificationNumberSet.resolve(listOf(dNumber, dNumber, current, current, current.copy(historical = true)))

            val set = resolution.shouldBeInstanceOf<Resolution.Resolved>().set
            set.current shouldBe pin(current.value)
            set.historical shouldBe setOf(pin(dNumber.value))
        }

        test("no identifiers gives NoIdentifiers") {
            PersonalIdentificationNumberSet.resolve(emptyList()) shouldBe Resolution.NoIdentifiers
        }

        test("only historical identifiers give NO_CURRENT") {
            PersonalIdentificationNumberSet.resolve(listOf(dNumber, oldNumber)) shouldBe Resolution.Unresolved(UnresolvedReason.NO_CURRENT)
        }

        test("two different current identifiers give SEVERAL_CURRENT") {
            val otherCurrent = RegisteredIdentifier(faker.fnr(), historical = false)

            PersonalIdentificationNumberSet.resolve(listOf(current, otherCurrent, dNumber)) shouldBe
                Resolution.Unresolved(UnresolvedReason.SEVERAL_CURRENT)
        }

        test("a malformed identifier is rejected, also a historical one") {
            shouldThrow<IllegalArgumentException> {
                PersonalIdentificationNumberSet.resolve(listOf(current, RegisteredIdentifier("invalid", historical = true)))
            }.message shouldBe "PersonalIdentificationNumber must be exactly 11 digits"
        }
    })

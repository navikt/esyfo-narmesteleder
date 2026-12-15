package no.nav.syfo.narmestelederrelasjon.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.changeFnr
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.insertPerson

class ExposedPersonIdentsLookupTest :
    FunSpec({
        val lookup = ExposedPersonIdentsLookup(TestDB.exposedDatabase)

        beforeTest {
            TestDB.clearAllData()
        }

        test("returns every fnr of the person from an old or a new fnr, and no other person's fnr") {
            val (oldFnr, newFnr, otherPersonFnr) = faker.distinctFnrs(3).map(::PersonalIdentificationNumber)
            changeFnr(insertPerson(oldFnr.value), newFnr.value)
            insertPerson(otherPersonFnr.value)

            assertSoftly {
                lookup.findIdents(oldFnr) shouldBe setOf(oldFnr, newFnr)
                lookup.findIdents(newFnr) shouldBe setOf(oldFnr, newFnr)
            }
        }

        test("returns only the given fnr when it is not in person_identification") {
            val unknown = PersonalIdentificationNumber(faker.fnr())

            lookup.findIdents(unknown) shouldBe setOf(unknown)
        }
    })

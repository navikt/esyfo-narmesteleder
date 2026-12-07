package no.nav.syfo.person.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import no.nav.syfo.TestDB
import no.nav.syfo.changeFnr
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.insertPerson
import no.nav.syfo.person.application.RegisteredPerson
import no.nav.syfo.removeIdents
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

class ExposedRelationPersonRepositoryTest :
    FunSpec({
        val repository = ExposedRelationPersonRepository(TestDB.exposedDatabase)
        val ada = RegisteredPerson("Ada", "Augusta", "Lovelace", LocalDate.of(1985, 12, 10))
        val longAgo = OffsetDateTime.of(2020, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)

        beforeTest {
            TestDB.clearAllData()
        }

        fun insertStoredPerson(fnr: String, status: PersonStatus = PersonStatus.PENDING, created: OffsetDateTime = longAgo) = insertPerson(fnr, status = status, firstName = "Old", lastName = "Name", created = created)

        // A person whose current fnr is not the one stored on the person shows that lookups go through person_identification.
        fun insertPersonWithNewFnr(oldFnr: String, newFnr: String, status: PersonStatus = PersonStatus.PENDING) = changeFnr(insertStoredPerson(oldFnr, status), newFnr)

        fun person(ident: String): ResultRow = transaction(TestDB.exposedDatabase) {
            (PersonIdentificationTable innerJoin PersonTable).selectAll().where { PersonIdentificationTable.fnr eq ident }.single()
        }

        test("findPending returns the current ident of the oldest pending persons with an ident, up to the limit") {
            val (withoutIdent, oldFnr, newFnr, enriched, newest) = faker.distinctFnrs(5)
            removeIdents(insertStoredPerson(withoutIdent, created = longAgo.minusDays(2)))
            insertPersonWithNewFnr(oldFnr, newFnr)
            insertStoredPerson(enriched, PersonStatus.ENRICHED, created = longAgo.minusDays(1))
            insertStoredPerson(newest, created = longAgo.plusDays(1))

            repository.findPending(1) shouldBe listOf(PersonalIdentificationNumber(newFnr))
        }

        test("saveEnrichment stores details for enriched persons and only the status for persons not found") {
            val (oldFnr, newFnr, notFound) = faker.distinctFnrs(3)
            insertPersonWithNewFnr(oldFnr, newFnr)
            insertStoredPerson(notFound)

            repository.saveEnrichment(
                enriched = mapOf(PersonalIdentificationNumber(newFnr) to ada),
                notFound = listOf(PersonalIdentificationNumber(notFound)),
            )

            assertSoftly(person(newFnr)) {
                this[PersonTable.status] shouldBe PersonStatus.ENRICHED.name
                this[PersonTable.fornavn] shouldBe ada.firstName
                this[PersonTable.mellomnavn] shouldBe ada.middleName
                this[PersonTable.etternavn] shouldBe ada.lastName
                this[PersonTable.foedselsdato] shouldBe ada.birthDate
            }
            assertSoftly(person(notFound)) {
                this[PersonTable.status] shouldBe PersonStatus.NOT_FOUND.name
                this[PersonTable.fornavn] shouldBe "Old"
            }
        }

        test("findExisting returns both the old and the new fnr of a person, but not an unknown fnr") {
            val (oldFnr, newFnr, unknown) = faker.distinctFnrs(3)
            insertPersonWithNewFnr(oldFnr, newFnr, status = PersonStatus.NOT_FOUND)

            repository.findExisting(listOf(newFnr, unknown, oldFnr).map(::PersonalIdentificationNumber)) shouldContainExactlyInAnyOrder
                listOf(newFnr, oldFnr).map(::PersonalIdentificationNumber)
        }

        test("updateRegisteredDetails updates details and timestamp without changing status and returns updated persons") {
            val (oldFnr, newFnr, unknown) = faker.distinctFnrs(3)
            insertPersonWithNewFnr(oldFnr, newFnr, status = PersonStatus.ENRICHED)
            val updatedBefore = person(newFnr)[PersonTable.updated]

            val updated = repository.updateRegisteredDetails(mapOf(PersonalIdentificationNumber(newFnr) to ada, PersonalIdentificationNumber(unknown) to ada))

            updated shouldBe setOf(PersonalIdentificationNumber(newFnr))
            assertSoftly(person(newFnr)) {
                this[PersonTable.status] shouldBe PersonStatus.ENRICHED.name
                this[PersonTable.fornavn] shouldBe ada.firstName
                this[PersonTable.mellomnavn] shouldBe ada.middleName
                this[PersonTable.etternavn] shouldBe ada.lastName
                this[PersonTable.foedselsdato] shouldBe ada.birthDate
                this[PersonTable.updated] shouldNotBe updatedBefore
            }
        }
    })

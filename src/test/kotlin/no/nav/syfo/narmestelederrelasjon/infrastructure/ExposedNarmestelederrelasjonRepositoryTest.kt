package no.nav.syfo.narmestelederrelasjon.infrastructure

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.changeFnr
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.insertPerson
import no.nav.syfo.narmestelederrelasjon.application.RevocableNarmestelederrelasjon
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

class ExposedNarmestelederrelasjonRepositoryTest :
    FunSpec({
        val now = Instant.parse("2026-02-01T12:00:00Z")
        val repository = ExposedNarmestelederrelasjonRepository(
            TestDB.exposedDatabase,
            Clock.fixed(now, ZoneOffset.UTC),
        )
        val (employeeIdent, managerIdent) = faker.distinctFnrs(2)
        val organizationNumber = OrganizationNumber(faker.orgnummer())
        val activeFrom = OffsetDateTime.ofInstant(now, ZoneOffset.UTC).minusDays(1)

        beforeTest {
            TestDB.clearAllData()
        }

        fun insertCurrentRelation(
            id: UUID = UUID.randomUUID(),
            from: OffsetDateTime = activeFrom,
            to: OffsetDateTime? = null,
            employee: String = employeeIdent,
            manager: String = managerIdent,
        ) {
            insertRelation(
                narmestelederId = id,
                employeeIdent = employee,
                managerIdent = manager,
                organizationNumber = organizationNumber.value,
                activeFrom = from,
                activeTo = to,
                email = "manager@example.com",
                mobile = "90000000",
                employerAdvancesPay = true,
            )
        }

        fun insertNamedPerson(ident: String, firstName: String, middleName: String? = null, lastName: String) = insertPerson(ident, firstName = firstName, middleName = middleName, lastName = lastName, birthDate = LocalDate.parse("1990-01-01"))

        test("returns a current relation with employee name") {
            val id = UUID.randomUUID()
            insertNamedPerson(employeeIdent, "Employee", "Middle", "Person")
            insertCurrentRelation(id)

            val relation = repository.findById(id)

            relation?.id shouldBe id
            relation?.organizationNumber shouldBe organizationNumber
            relation?.employeeIdent shouldBe PersonalIdentificationNumber(employeeIdent)
            relation?.employeeFirstName shouldBe "Employee"
            relation?.isActive shouldBe true
        }

        test("returns names as null when person projections are absent") {
            val id = UUID.randomUUID()
            insertCurrentRelation(id)

            val relation = repository.findById(id)

            relation?.employeeFirstName.shouldBeNull()
        }

        test("finds the employee's name when the relation is stored on another fnr of the employee") {
            val (oldFnr, newFnr) = faker.distinctFnrs(2)
            changeFnr(insertNamedPerson(oldFnr, "Employee", lastName = "Person"), newFnr)
            val id = UUID.randomUUID()
            insertCurrentRelation(id, employee = newFnr)

            repository.findById(id)?.employeeFirstName shouldBe "Employee"
        }

        test("marks a revoked relation as inactive") {
            val id = UUID.randomUUID()
            insertCurrentRelation(id, to = activeFrom.plusSeconds(1))

            repository.findById(id)?.isActive shouldBe false
        }

        test("marks a future relation as inactive") {
            val id = UUID.randomUUID()
            insertCurrentRelation(id, from = activeFrom.plusDays(2))

            repository.findById(id)?.isActive shouldBe false
        }

        test("returns null for an unknown relation") {
            repository.findById(UUID.randomUUID()).shouldBeNull()
        }

        test("finds a revocable relation with both parties and organization without a person projection") {
            val id = UUID.randomUUID()
            insertCurrentRelation(id)

            repository.findRevocableById(id) shouldBe RevocableNarmestelederrelasjon(
                id = id,
                employeeIdent = PersonalIdentificationNumber(employeeIdent),
                managerIdent = PersonalIdentificationNumber(managerIdent),
                organizationNumber = organizationNumber,
                isActive = true,
            )
        }

        test("finds a revoked relation as inactive") {
            val id = UUID.randomUUID()
            insertCurrentRelation(id, to = activeFrom.plusSeconds(1))

            repository.findRevocableById(id)?.isActive shouldBe false
        }

        test("finds a future-dated relation as revocable") {
            val id = UUID.randomUUID()
            insertCurrentRelation(id, from = activeFrom.plusDays(2))

            repository.findRevocableById(id)?.isActive shouldBe true
        }

        test("returns null for an unknown revoke id") {
            insertCurrentRelation()

            repository.findRevocableById(UUID.randomUUID()).shouldBeNull()
        }

        test("does not return a revoke relation belonging to another id") {
            val other = UUID.randomUUID()
            val wanted = UUID.randomUUID()
            val (otherEmployee, otherManager) = faker.distinctFnrs(2)
            insertCurrentRelation(other, employee = otherEmployee, manager = otherManager)
            insertCurrentRelation(wanted)

            repository.findRevocableById(other)?.employeeIdent shouldBe PersonalIdentificationNumber(otherEmployee)
            repository.findRevocableById(other)?.managerIdent shouldBe PersonalIdentificationNumber(otherManager)
            repository.findRevocableById(wanted)?.employeeIdent shouldBe PersonalIdentificationNumber(employeeIdent)
        }
    })

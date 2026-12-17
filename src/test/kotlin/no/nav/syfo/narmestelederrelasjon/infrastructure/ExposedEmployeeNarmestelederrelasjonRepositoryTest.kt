package no.nav.syfo.narmestelederrelasjon.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.changeFnr
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.insertPerson
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private val employee = PersonalIdentificationNumber(faker.fnr())
private val managerIdent = faker.fnr()
private val organizationNumber = faker.orgnummer()
private val now = OffsetDateTime.parse("2026-02-01T12:00:00Z")

class ExposedEmployeeNarmestelederrelasjonRepositoryTest :
    FunSpec({
        val repository = ExposedEmployeeNarmestelederrelasjonRepository(
            TestDB.exposedDatabase,
            Clock.fixed(now.toInstant(), ZoneOffset.UTC),
        )

        beforeTest {
            TestDB.clearAllData()
        }

        test("returns active relations across organizations sorted by organization number") {
            val (lowerOrganization, higherOrganization) = List(2) { faker.orgnummer() }.sorted()
            insertEmployeeRelation(organization = higherOrganization, id = UUID(0, 2))
            insertEmployeeRelation(organization = lowerOrganization, id = UUID(0, 1))
            val result = repository.findActive(employee, null)
            result.map { it.organizationNumber.value } shouldBe listOf(lowerOrganization, higherOrganization)
            result.map { it.id } shouldBe listOf(UUID(0, 1), UUID(0, 2))
            result.first().activeFrom shouldBe now.minusDays(1).toInstant()
        }

        test("orders by newest activeFrom within an organization and then database row id ascending") {
            insertEmployeeRelation(id = UUID(0, 3), from = now.minusDays(2))
            insertEmployeeRelation(id = UUID(0, 2), from = now.minusDays(1))
            insertEmployeeRelation(id = UUID(0, 1), from = now.minusDays(1))
            repository.findActive(employee, null).map { it.id } shouldBe listOf(UUID(0, 2), UUID(0, 1), UUID(0, 3))
        }

        test("filters by organization number when provided") {
            val otherOrganization = faker.orgnummer()
            insertEmployeeRelation()
            insertEmployeeRelation(organization = otherOrganization)
            repository.findActive(employee, OrganizationNumber(otherOrganization)).map { it.organizationNumber.value } shouldBe listOf(otherOrganization)
        }

        test("returns only the employee's relations that have started and not ended at now") {
            insertEmployeeRelation(id = UUID(0, 1), to = now.minusSeconds(1))
            insertEmployeeRelation(id = UUID(0, 2), from = now.plusDays(1))
            insertEmployeeRelation(id = UUID(0, 3), from = now.minusSeconds(1))
            insertEmployeeRelation(id = UUID(0, 4), from = now)
            insertEmployeeRelation(id = UUID(0, 5), employeeIdent = faker.fnr())
            repository.findActive(employee, null).map { it.id } shouldBe listOf(UUID(0, 4), UUID(0, 3))
        }

        test("keeps the relation with null raw names when the manager person row is missing") {
            insertEmployeeRelation()
            val result = repository.findActive(employee, null).single()
            result.managerFirstName shouldBe null
            result.managerMiddleName shouldBe null
            result.managerLastName shouldBe null
        }

        test("maps manager mobile and raw names") {
            insertManagerPerson()
            insertEmployeeRelation(mobile = "90000000")
            val result = repository.findActive(employee, null).single()
            result.managerMobile shouldBe "90000000"
            result.managerFirstName shouldBe "Manager"
            result.managerMiddleName shouldBe "Middle"
            result.managerLastName shouldBe "Person"
        }

        test("finds the manager's name when the relation is stored on another fnr of the manager") {
            val (oldFnr, newFnr) = faker.distinctFnrs(2)
            changeFnr(insertPerson(oldFnr, firstName = "Manager", lastName = "Person"), newFnr)
            insertEmployeeRelation(manager = newFnr)

            repository.findActive(employee, null).single().managerFirstName shouldBe "Manager"
        }

        test("returns the employee's relations on every fnr of the person") {
            val (oldFnr, newFnr) = faker.distinctFnrs(2)
            changeFnr(insertPerson(oldFnr), newFnr)
            insertEmployeeRelation(id = UUID(0, 1), employeeIdent = oldFnr)
            insertEmployeeRelation(id = UUID(0, 2), employeeIdent = newFnr)
            insertEmployeeRelation(id = UUID(0, 3))

            assertSoftly {
                listOf(oldFnr, newFnr).forEach { fnr ->
                    repository.findActive(PersonalIdentificationNumber(fnr), null).map { it.id } shouldBe listOf(UUID(0, 1), UUID(0, 2))
                }
            }
        }

        test("returns all active relations without a result limit") {
            repeat(150) { insertEmployeeRelation() }
            repository.findActive(employee, null).shouldHaveSize(150)
        }

        test("returns an empty list when the employee has no relations") {
            repository.findActive(employee, null) shouldBe emptyList()
        }

        test("returns an empty list when the organization has no matches") {
            insertEmployeeRelation()
            repository.findActive(employee, OrganizationNumber(faker.orgnummer())) shouldBe emptyList()
        }

        test("returns the raw manager email without parsing separators, invalid addresses or whitespace") {
            val raw = " first@example.com , invalid-address; second@example.com; "
            insertEmployeeRelation(email = raw)
            repository.findActive(employee, null).single().managerEmail shouldBe raw
        }
    })

private fun insertManagerPerson() = insertPerson(managerIdent, firstName = "Manager", middleName = "Middle", lastName = "Person")

private fun insertEmployeeRelation(
    id: UUID = UUID.randomUUID(),
    organization: String = organizationNumber,
    employeeIdent: String = employee.value,
    manager: String = managerIdent,
    from: OffsetDateTime = now.minusDays(1),
    to: OffsetDateTime? = null,
    email: String = "manager@example.com",
    mobile: String = "99999999",
) {
    insertRelation(
        narmestelederId = id,
        employeeIdent = employeeIdent,
        managerIdent = manager,
        organizationNumber = organization,
        activeFrom = from,
        activeTo = to,
        email = email,
        mobile = mobile,
    )
}

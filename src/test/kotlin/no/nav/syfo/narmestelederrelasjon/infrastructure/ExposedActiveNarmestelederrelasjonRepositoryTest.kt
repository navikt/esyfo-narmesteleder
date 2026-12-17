package no.nav.syfo.narmestelederrelasjon.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.changeFnr
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.insertPerson
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private val employeeIdent = PersonalIdentificationNumber(faker.fnr())
private val currentManagerIdent = faker.fnr()
private val organizationNumber = OrganizationNumber(faker.orgnummer())
private val activeFrom = OffsetDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)

class ExposedActiveNarmestelederrelasjonRepositoryTest :
    FunSpec({
        val repository = ExposedActiveNarmestelederrelasjonRepository(TestDB.exposedDatabase)

        beforeTest {
            TestDB.clearAllData()
        }

        test("findActive returns only active relations for the given employee and organization") {
            val narmestelederId = UUID.fromString("4ffc41ed-75df-4802-9867-b5262783da5d")
            insertActiveRelation(id = narmestelederId, from = activeFrom)
            val (formerManager, otherOrganizationManager, otherEmployeeManager, otherEmployee) = faker.distinctFnrs(4)
            insertActiveRelation(managerIdent = formerManager, from = activeFrom.minusYears(1), to = activeFrom)
            insertActiveRelation(managerIdent = otherOrganizationManager, organization = faker.orgnummer(), from = activeFrom)
            insertActiveRelation(managerIdent = otherEmployeeManager, employee = otherEmployee, from = activeFrom)

            val result = repository.findActive(employeeIdent, organizationNumber)

            result.size shouldBe 1
            result.first().id shouldBe narmestelederId
            result.first().managerIdent shouldBe PersonalIdentificationNumber(currentManagerIdent)
            result.first().employeeIdent shouldBe employeeIdent
            result.first().managerEmail shouldBe "leder@example.com"
            result.first().activeFrom shouldBe activeFrom.toInstant()
        }

        test("findActive orders multiple active relations by newest aktiv_fom first") {
            val (earlierManager, laterManager) = faker.distinctFnrs(2)
            insertActiveRelation(managerIdent = earlierManager, from = activeFrom.minusMonths(1))
            insertActiveRelation(managerIdent = laterManager, from = activeFrom)

            repository.findActive(employeeIdent, organizationNumber).map { it.managerIdent.value } shouldBe
                listOf(laterManager, earlierManager)
        }

        test("findActive orders relations with the same aktiv_fom by id descending") {
            val (lowerIdManager, higherIdManager) = faker.distinctFnrs(2)
            insertActiveRelation(
                id = UUID.fromString("00000000-0000-0000-0000-000000000001"),
                managerIdent = lowerIdManager,
                from = activeFrom,
            )
            insertActiveRelation(
                id = UUID.fromString("00000000-0000-0000-0000-000000000002"),
                managerIdent = higherIdManager,
                from = activeFrom,
            )

            repository.findActive(employeeIdent, organizationNumber).map { it.managerIdent.value } shouldBe
                listOf(higherIdManager, lowerIdManager)
        }

        test("findActive returns an empty list when no relation exists") {
            repository.findActive(employeeIdent, organizationNumber) shouldBe emptyList()
        }

        test("findActive returns stored manager email without parsing it") {
            insertActiveRelation(email = "leder@nav", from = activeFrom)

            repository.findActive(employeeIdent, organizationNumber).single().managerEmail shouldBe "leder@nav"
        }

        test("findActive finds the employee's relations on every fnr of the person and returns the stored fnr") {
            val (oldFnr, newFnr, oldFnrManager, newFnrManager) = faker.distinctFnrs(4)
            changeFnr(insertPerson(oldFnr), newFnr)
            insertActiveRelation(managerIdent = oldFnrManager, employee = oldFnr, from = activeFrom.minusDays(1))
            insertActiveRelation(managerIdent = newFnrManager, employee = newFnr, from = activeFrom)
            insertActiveRelation(employee = employeeIdent.value, from = activeFrom)

            assertSoftly {
                listOf(oldFnr, newFnr).forEach { fnr ->
                    repository.findActive(PersonalIdentificationNumber(fnr), organizationNumber)
                        .map { it.managerIdent.value to it.employeeIdent.value } shouldBe
                        listOf(newFnrManager to newFnr, oldFnrManager to oldFnr)
                }
            }
        }
    })

private fun insertActiveRelation(
    id: UUID = UUID.randomUUID(),
    managerIdent: String = currentManagerIdent,
    email: String = "leder@example.com",
    employee: String = employeeIdent.value,
    organization: String = organizationNumber.value,
    from: OffsetDateTime,
    to: OffsetDateTime? = null,
) {
    insertRelation(
        narmestelederId = id,
        employeeIdent = employee,
        managerIdent = managerIdent,
        organizationNumber = organization,
        activeFrom = from,
        activeTo = to,
        email = email,
        mobile = "99887766",
    )
}

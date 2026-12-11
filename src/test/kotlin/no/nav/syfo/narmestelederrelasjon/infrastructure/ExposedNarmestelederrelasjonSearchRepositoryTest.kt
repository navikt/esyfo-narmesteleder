package no.nav.syfo.narmestelederrelasjon.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.changeFnr
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.insertPerson
import no.nav.syfo.narmestelederrelasjon.application.search.NarmestelederrelasjonSearchQuery
import no.nav.syfo.narmestelederrelasjon.application.search.SearchName
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private val ORGANIZATION_NUMBER = faker.orgnummer()

class ExposedNarmestelederrelasjonSearchRepositoryTest :
    FunSpec({
        val fixedInstant = Instant.parse("2026-02-01T12:00:00Z")
        val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)
        val repository = ExposedNarmestelederrelasjonSearchRepository(TestDB.exposedDatabase, fixedClock)
        val now = OffsetDateTime.ofInstant(fixedInstant, ZoneOffset.UTC)
        val orgNumber = OrganizationNumber(ORGANIZATION_NUMBER)

        beforeTest {
            TestDB.clearAllData()
        }

        context("search") {
            test("returns active linemanager relations with names for both employee and manager") {
                val (employeeFnr, managerFnr) = faker.distinctFnrs(2)
                val narmestelederId = UUID.randomUUID()
                insertSearchPerson(employeeFnr, firstName = "Ola", middleName = "Mellom", lastName = "Nordmann")
                insertSearchPerson(managerFnr, firstName = "Kari", lastName = "Nordmann")
                insertSearchRelation(
                    employeeFnr = employeeFnr,
                    managerFnr = managerFnr,
                    email = "kari@example.com",
                    mobile = "90000000",
                    narmestelederId = narmestelederId,
                )

                val results = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        pageSize = 50,
                    ),
                )

                results.shouldHaveSize(1)
                val relation = results.single().linemanager
                relation.id shouldBe narmestelederId
                relation.orgNumber shouldBe orgNumber
                relation.activeFrom shouldBe now.minusDays(1).toInstant()
                relation.employee.nationalIdentificationNumber shouldBe PersonalIdentificationNumber(employeeFnr)
                relation.employee.name shouldBe SearchName(
                    firstName = "Ola",
                    middleName = "Mellom",
                    lastName = "Nordmann",
                )
                relation.manager.nationalIdentificationNumber shouldBe PersonalIdentificationNumber(managerFnr)
                relation.manager.name shouldBe SearchName(
                    firstName = "Kari",
                    middleName = null,
                    lastName = "Nordmann",
                )
                relation.manager.email shouldBe "kari@example.com"
                relation.manager.mobile shouldBe "90000000"
            }

            test("keeps active relations when person rows are missing and returns null names") {
                insertSearchRelation(
                    employeeFnr = faker.fnr(),
                    managerFnr = faker.fnr(),
                )

                val results = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        pageSize = 50,
                    ),
                )

                results.shouldHaveSize(1)
                val relation = results.single().linemanager
                relation.employee.name.shouldBeNull()
                relation.manager.name.shouldBeNull()
            }

            test("filters on orgnumber, manager fnr, activeTom null and activeFrom not in the future") {
                val (expectedEmployeeFnr, expectedManagerFnr, otherManagerFnr) = faker.distinctFnrs(3)
                val (otherOrganizationEmployeeFnr, expiredEmployeeFnr, futureEmployeeFnr, otherManagerEmployeeFnr) = faker.distinctFnrs(4)
                insertSearchRelation(
                    employeeFnr = expectedEmployeeFnr,
                    managerFnr = expectedManagerFnr,
                )
                insertSearchRelation(
                    employeeFnr = otherOrganizationEmployeeFnr,
                    managerFnr = expectedManagerFnr,
                    orgnummer = faker.orgnummer(),
                )
                insertSearchRelation(
                    employeeFnr = expiredEmployeeFnr,
                    managerFnr = expectedManagerFnr,
                    aktivTom = now.minusDays(1),
                )
                insertSearchRelation(
                    employeeFnr = futureEmployeeFnr,
                    managerFnr = expectedManagerFnr,
                    aktivFom = now.plusDays(1),
                )
                insertSearchRelation(
                    employeeFnr = otherManagerEmployeeFnr,
                    managerFnr = otherManagerFnr,
                )

                val results = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        managerNationalIdentificationNumber = PersonalIdentificationNumber(expectedManagerFnr),
                        pageSize = 50,
                    ),
                )

                results.map { it.linemanager.employee.nationalIdentificationNumber.value } shouldBe listOf(expectedEmployeeFnr)
            }

            test("filters on employee national identification number") {
                val (expectedEmployeeFnr, otherEmployeeFnr, managerFnr) = faker.distinctFnrs(3)
                insertSearchRelation(
                    employeeFnr = expectedEmployeeFnr,
                    managerFnr = managerFnr,
                )
                insertSearchRelation(
                    employeeFnr = otherEmployeeFnr,
                    managerFnr = managerFnr,
                )

                val results = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        employeeNationalIdentificationNumber = PersonalIdentificationNumber(expectedEmployeeFnr),
                        pageSize = 50,
                    ),
                )

                results.map { it.linemanager.employee.nationalIdentificationNumber.value } shouldBe listOf(expectedEmployeeFnr)
            }

            test("searches names for either employee or manager") {
                val (employeeFnr, managerFnr, otherEmployeeFnr, otherManagerFnr) = faker.distinctFnrs(4)
                insertSearchPerson(employeeFnr, firstName = "Ola", lastName = "Nordmann")
                insertSearchPerson(managerFnr, firstName = "Kari", lastName = "Lunde")
                insertSearchPerson(otherEmployeeFnr, firstName = "Anne", lastName = "Hansen")
                insertSearchPerson(otherManagerFnr, firstName = "Ola", lastName = "Bjerke")
                insertSearchRelation(employeeFnr = employeeFnr, managerFnr = managerFnr)
                insertSearchRelation(employeeFnr = otherEmployeeFnr, managerFnr = otherManagerFnr)

                val results = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        text = "ola",
                        pageSize = 50,
                    ),
                )

                results.map { it.linemanager.employee.nationalIdentificationNumber.value } shouldBe
                    listOf(otherEmployeeFnr, employeeFnr)
            }

            test("treats LIKE wildcard characters in name searches as literals") {
                val (employeeFnr, managerFnr) = faker.distinctFnrs(2)
                insertSearchPerson(employeeFnr, firstName = "Ola", lastName = "Nordmann")
                insertSearchRelation(employeeFnr = employeeFnr, managerFnr = managerFnr)

                val results = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        text = "%",
                        pageSize = 50,
                    ),
                )

                results.shouldHaveSize(0)
            }

            test("searches national identification numbers for either employee or manager") {
                val (searchedFnr, employeeFnr, managerFnr) = faker.distinctFnrs(3)
                val nationalIdentificationNumber = PersonalIdentificationNumber(searchedFnr)
                insertSearchRelation(employeeFnr = nationalIdentificationNumber.value, managerFnr = managerFnr)
                insertSearchRelation(employeeFnr = employeeFnr, managerFnr = nationalIdentificationNumber.value)

                val results = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        nationalIdentificationNumber = nationalIdentificationNumber,
                        pageSize = 50,
                    ),
                )

                results.map { it.linemanager.employee.nationalIdentificationNumber.value } shouldBe
                    listOf(nationalIdentificationNumber.value, employeeFnr)
            }

            test("filters on whether an employee has an active sick leave") {
                val (activeEmployeeFnr, expiredEmployeeFnr, revokedEmployeeFnr, revokedInFutureEmployeeFnr, noSickLeaveEmployeeFnr) =
                    faker.distinctFnrs(5)
                val managerFnr = faker.fnr()
                listOf(
                    activeEmployeeFnr,
                    expiredEmployeeFnr,
                    revokedEmployeeFnr,
                    revokedInFutureEmployeeFnr,
                    noSickLeaveEmployeeFnr,
                ).forEach {
                    insertSearchRelation(employeeFnr = it, managerFnr = managerFnr)
                }
                val today = now.toLocalDate()
                insertSendtSykmelding(fnr = activeEmployeeFnr, tom = today)
                insertSendtSykmelding(
                    fnr = noSickLeaveEmployeeFnr,
                    orgnummer = faker.orgnummer(),
                    tom = today.plusDays(1),
                )
                insertSendtSykmelding(fnr = expiredEmployeeFnr, tom = today.minusDays(1))
                insertSendtSykmelding(
                    fnr = revokedEmployeeFnr,
                    tom = today.plusDays(1),
                    revokedDate = today.minusDays(1),
                )
                insertSendtSykmelding(
                    fnr = revokedInFutureEmployeeFnr,
                    tom = today.plusDays(1),
                    revokedDate = today,
                )

                val activeResults = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        hasActiveSickLeave = true,
                        pageSize = 50,
                    ),
                )
                val inactiveResults = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        hasActiveSickLeave = false,
                        pageSize = 50,
                    ),
                )
                val unfilteredResults = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        pageSize = 50,
                    ),
                )

                activeResults.map { it.linemanager.employee.nationalIdentificationNumber.value } shouldBe
                    listOf(activeEmployeeFnr, revokedInFutureEmployeeFnr)
                inactiveResults.map { it.linemanager.employee.nationalIdentificationNumber.value } shouldBe
                    listOf(expiredEmployeeFnr, revokedEmployeeFnr, noSickLeaveEmployeeFnr)
                unfilteredResults.map { it.linemanager.employee.nationalIdentificationNumber.value } shouldBe
                    listOf(
                        activeEmployeeFnr,
                        expiredEmployeeFnr,
                        revokedEmployeeFnr,
                        revokedInFutureEmployeeFnr,
                        noSickLeaveEmployeeFnr,
                    )
            }

            test("sorts employee names case-insensitively by first name, last name, and relation id") {
                val (bente, firstAda, secondAda, adaSol, missingPerson) = faker.distinctFnrs(5)
                val managerFnr = faker.fnr()
                insertSearchPerson(bente, firstName = "Bente", lastName = "Andersen")
                insertSearchPerson(firstAda, firstName = "Ada", lastName = "Lund")
                insertSearchPerson(secondAda, firstName = "ada", lastName = "lund")
                insertSearchPerson(adaSol, firstName = "ADA", lastName = "Sol")
                val benteId = insertSearchRelation(
                    employeeFnr = bente,
                    managerFnr = managerFnr,
                )
                val firstAdaId = insertSearchRelation(
                    employeeFnr = firstAda,
                    managerFnr = managerFnr,
                )
                val secondAdaId = insertSearchRelation(
                    employeeFnr = secondAda,
                    managerFnr = managerFnr,
                )
                val adaSolId = insertSearchRelation(
                    employeeFnr = adaSol,
                    managerFnr = managerFnr,
                )
                val missingPersonId = insertSearchRelation(
                    employeeFnr = missingPerson,
                    managerFnr = managerFnr,
                )

                val results = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        pageSize = 50,
                    ),
                )

                results.map { it.cursor.id } shouldBe
                    listOf(firstAdaId, secondAdaId, adaSolId, benteId, missingPersonId)
            }

            test("paginates stably through equal and missing employee names") {
                val (bente, firstAda, secondAda) = faker.distinctFnrs(3)
                val (adaWithoutLastName, secondAdaWithoutLastName, firstMissingPerson, secondMissingPerson) = faker.distinctFnrs(4)
                val managerFnr = faker.fnr()
                insertSearchPerson(bente, firstName = "Bente", lastName = "Andersen")
                insertSearchPerson(firstAda, firstName = "Ada", lastName = "Lund")
                insertSearchPerson(secondAda, firstName = "ada", lastName = "lund")
                insertSearchPerson(adaWithoutLastName, firstName = "Ada")
                insertSearchPerson(secondAdaWithoutLastName, firstName = "ada")
                val benteId = insertSearchRelation(
                    employeeFnr = bente,
                    managerFnr = managerFnr,
                )
                val firstAdaId = insertSearchRelation(
                    employeeFnr = firstAda,
                    managerFnr = managerFnr,
                )
                val secondAdaId = insertSearchRelation(
                    employeeFnr = secondAda,
                    managerFnr = managerFnr,
                )
                val adaWithoutLastNameId = insertSearchRelation(
                    employeeFnr = adaWithoutLastName,
                    managerFnr = managerFnr,
                )
                val secondAdaWithoutLastNameId = insertSearchRelation(
                    employeeFnr = secondAdaWithoutLastName,
                    managerFnr = managerFnr,
                )
                val firstMissingPersonId = insertSearchRelation(
                    employeeFnr = firstMissingPerson,
                    managerFnr = managerFnr,
                )
                val secondMissingPersonId = insertSearchRelation(
                    employeeFnr = secondMissingPerson,
                    managerFnr = managerFnr,
                )

                val firstPage = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        pageSize = 2,
                    ),
                )
                val secondPage = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        pageSize = 2,
                        cursor = firstPage.take(2).last().cursor,
                    ),
                )
                val thirdPage = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        pageSize = 2,
                        cursor = secondPage.take(2).last().cursor,
                    ),
                )

                val fourthPage = repository.search(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        pageSize = 2,
                        cursor = thirdPage.take(2).last().cursor,
                    ),
                )

                (
                    firstPage.take(2).map { it.cursor.id } +
                        secondPage.take(2).map { it.cursor.id } +
                        thirdPage.take(2).map { it.cursor.id } +
                        fourthPage.map { it.cursor.id }
                    ) shouldBe listOf(
                    firstAdaId,
                    secondAdaId,
                    adaWithoutLastNameId,
                    secondAdaWithoutLastNameId,
                    benteId,
                    firstMissingPersonId,
                    secondMissingPersonId,
                )
            }
        }

        test("search finds the employee's relations on every fnr of the person, with the person's name, one page at a time") {
            val (oldFnr, newFnr, managerFnr, otherEmployeeFnr) = faker.distinctFnrs(4)
            changeFnr(insertSearchPerson(oldFnr, firstName = "Ola", lastName = "Nordmann"), newFnr)
            insertSearchPerson(otherEmployeeFnr, firstName = "Anne", lastName = "Aas")
            insertSearchRelation(employeeFnr = otherEmployeeFnr, managerFnr = managerFnr)
            val onOldFnr = insertSearchRelation(employeeFnr = oldFnr, managerFnr = managerFnr)
            val onNewFnr = insertSearchRelation(employeeFnr = newFnr, managerFnr = managerFnr)
            val query = NarmestelederrelasjonSearchQuery(
                orgNumber = orgNumber,
                employeeNationalIdentificationNumber = PersonalIdentificationNumber(newFnr),
                pageSize = 1,
            )

            val firstQuery = repository.search(query)
            val secondPage = repository.search(query.copy(cursor = firstQuery.first().cursor))
            val rows = firstQuery.take(1) + secondPage

            assertSoftly {
                // The relation that sorts first does not match, so filtering after LIMIT would lose the lookahead row.
                firstQuery.map { it.cursor.id } shouldBe listOf(onOldFnr, onNewFnr)
                rows.map { it.cursor.id } shouldBe listOf(onOldFnr, onNewFnr)
                rows.map { it.linemanager.employee.nationalIdentificationNumber.value } shouldBe listOf(oldFnr, newFnr)
                rows.map { it.linemanager.employee.name } shouldBe
                    List(2) { SearchName(firstName = "Ola", middleName = null, lastName = "Nordmann") }
            }
        }

        test("search matches the manager and ident filters on every fnr of the person within the organization") {
            val (oldFnr, newFnr, otherFnr) = faker.distinctFnrs(3)
            changeFnr(insertSearchPerson(oldFnr), newFnr)
            val asManager = insertSearchRelation(employeeFnr = otherFnr, managerFnr = oldFnr)
            val asEmployee = insertSearchRelation(employeeFnr = newFnr, managerFnr = otherFnr)
            val otherOrgNumber = generateSequence { faker.orgnummer() }.first { it != orgNumber.value }
            insertSearchRelation(employeeFnr = oldFnr, managerFnr = newFnr, orgnummer = otherOrgNumber)

            suspend fun relationIds(query: NarmestelederrelasjonSearchQuery) = repository.search(query).map { it.cursor.id }

            assertSoftly {
                relationIds(
                    NarmestelederrelasjonSearchQuery(
                        orgNumber = orgNumber,
                        managerNationalIdentificationNumber = PersonalIdentificationNumber(newFnr),
                        pageSize = 50,
                    ),
                ) shouldBe listOf(asManager)
                listOf(oldFnr, newFnr).forEach { fnr ->
                    relationIds(
                        NarmestelederrelasjonSearchQuery(
                            orgNumber = orgNumber,
                            nationalIdentificationNumber = PersonalIdentificationNumber(fnr),
                            pageSize = 50,
                        ),
                    ) shouldBe listOf(asManager, asEmployee)
                }
            }
        }
    })

private fun insertSearchPerson(
    fnr: String,
    firstName: String? = null,
    middleName: String? = null,
    lastName: String? = null,
) = insertPerson(fnr, firstName = firstName, middleName = middleName, lastName = lastName, birthDate = LocalDate.parse("1990-01-01"))

private fun insertSearchRelation(
    employeeFnr: String,
    managerFnr: String,
    orgnummer: String = ORGANIZATION_NUMBER,
    aktivFom: OffsetDateTime = OffsetDateTime.parse("2026-01-31T12:00:00Z"),
    aktivTom: OffsetDateTime? = null,
    email: String = "leder@example.com",
    mobile: String = "99999999",
    narmestelederId: UUID = UUID.randomUUID(),
): Int = insertRelation(
    narmestelederId = narmestelederId,
    employeeIdent = employeeFnr,
    managerIdent = managerFnr,
    organizationNumber = orgnummer,
    activeFrom = aktivFom,
    activeTo = aktivTom,
    email = email,
    mobile = mobile,
    employerAdvancesPay = true,
)

private object SendtSykmeldingSeedTable : Table("sendt_sykmelding") {
    val sykmeldingId = javaUUID("sykmelding_id")
    val orgnummer = varchar("orgnummer", 9)
    val syketilfelleStartDato = date("syketilfelle_startdato").nullable()
    val fnr = text("fnr")
    val fom = date("fom")
    val tom = date("tom")
    val revokedDate = date("revoked_date").nullable()
}

private fun insertSendtSykmelding(
    fnr: String,
    orgnummer: String = ORGANIZATION_NUMBER,
    tom: LocalDate,
    revokedDate: LocalDate? = null,
) {
    transaction(TestDB.exposedDatabase) {
        SendtSykmeldingSeedTable.insert {
            it[sykmeldingId] = UUID.randomUUID()
            it[SendtSykmeldingSeedTable.orgnummer] = orgnummer
            it[syketilfelleStartDato] = tom.minusDays(10)
            it[SendtSykmeldingSeedTable.fnr] = fnr
            it[fom] = tom.minusDays(20)
            it[SendtSykmeldingSeedTable.tom] = tom
            it[SendtSykmeldingSeedTable.revokedDate] = revokedDate
        }
    }
}

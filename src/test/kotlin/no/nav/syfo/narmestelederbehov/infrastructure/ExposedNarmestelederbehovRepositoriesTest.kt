package no.nav.syfo.narmestelederbehov.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import no.nav.syfo.TestDB
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederbehov.application.BehovPersonName
import no.nav.syfo.narmestelederbehov.application.CreateBehovResult
import no.nav.syfo.narmestelederbehov.application.MarkFulfilledResult
import no.nav.syfo.narmestelederbehov.application.NewNarmestelederbehov
import no.nav.syfo.narmestelederbehov.domain.BehovReason
import no.nav.syfo.narmestelederbehov.domain.BehovStatus
import no.nav.syfo.narmestelederbehov.domain.Employee
import no.nav.syfo.narmestelederbehov.domain.Narmestelederbehov
import no.nav.syfo.narmestelederbehov.domain.NarmestelederbehovId
import java.time.Instant
import java.util.UUID

class ExposedNarmestelederbehovRepositoriesTest :
    FunSpec({
        val readRepository = ExposedNarmestelederbehovReadRepository(TestDB.exposedDatabase)
        val fulfillmentRepository = ExposedNarmestelederbehovFulfillmentRepository(TestDB.exposedDatabase)
        val lifecycleRepository = ExposedNarmestelederbehovLifecycleRepository(TestDB.exposedDatabase)
        val now = Instant.parse("2026-10-01T10:00:00Z")
        val cutoff = now.minusSeconds(10)

        beforeTest {
            TestDB.clearAllData()
        }

        test("reads every response field without changing the row") {
            val row = insertNarmestelederbehov(
                behovReason = BehovReason.DEAKTIVERT_LEDER,
                fornavn = "First",
                mellomnavn = "Middle",
                etternavn = "Last",
                narmestelederFnr = null,
            )
            val id = NarmestelederbehovId(row.id)
            val result = requireNotNull(readRepository.findDetails(id))
            assertSoftly {
                result.id shouldBe id
                result.employeeIdent shouldBe PersonalIdentificationNumber(row.sykmeldtFnr)
                result.organizationNumber shouldBe OrganizationNumber(row.orgnummer)
                result.mainOrganizationNumber shouldBe row.hovedenhetOrgnummer
                result.managerIdent.shouldBeNull()
                result.firstName shouldBe "First"
                result.middleName shouldBe "Middle"
                result.lastName shouldBe "Last"
                result.created shouldBe row.created
                result.updated shouldBe row.updated
                result.status shouldBe row.behovStatus
                result.reason shouldBe row.behovReason
                readRepository.findDetails(NarmestelederbehovId(UUID.randomUUID())).shouldBeNull()
                findStoredNarmestelederbehov(row.id) shouldBe row
            }
        }

        test("saves only the employee name columns") {
            val before = insertNarmestelederbehov()
            val id = NarmestelederbehovId(before.id)

            readRepository.saveEmployeeName(
                id = id,
                name = BehovPersonName(firstName = "First", middleName = "Middle", lastName = "Last"),
            )

            assertSoftly(requireNotNull(findStoredNarmestelederbehov(before.id))) {
                fornavn shouldBe "First"
                mellomnavn shouldBe "Middle"
                etternavn shouldBe "Last"
                copy(fornavn = null, mellomnavn = null, etternavn = null, updated = before.updated) shouldBe before
            }
        }

        test("finds a behov for fulfillment and returns null for missing id") {
            val row = insertNarmestelederbehov()
            val id = NarmestelederbehovId(row.id)

            assertSoftly {
                fulfillmentRepository.findForFulfillment(id) shouldBe Narmestelederbehov(
                    id,
                    Employee(PersonalIdentificationNumber(row.sykmeldtFnr), OrganizationNumber(row.orgnummer)),
                )
                fulfillmentRepository.findForFulfillment(NarmestelederbehovId(UUID.randomUUID())).shouldBeNull()
            }
        }

        test("marks a behov with dialog id without overwriting unrelated fields") {
            val dialogId = UUID.randomUUID()
            val before = insertNarmestelederbehov(
                dialogId = dialogId,
                fornavn = "Employee",
                mellomnavn = "Middle",
                etternavn = "Name",
                narmestelederFnr = faker.fnr(),
                behovStatus = BehovStatus.BEHOV_EXPIRED,
            )
            val id = NarmestelederbehovId(before.id)

            val result = fulfillmentRepository.markFulfilled(id)

            assertSoftly(requireNotNull(findStoredNarmestelederbehov(before.id))) {
                result shouldBe MarkFulfilledResult.Marked(id, dialogId)
                behovStatus shouldBe BehovStatus.BEHOV_FULFILLED
                copy(behovStatus = before.behovStatus, updated = before.updated) shouldBe before
            }
        }

        test("marks a behov with no dialog and returns Missing for an absent row") {
            val id = NarmestelederbehovId(insertNarmestelederbehov().id)

            val marked = fulfillmentRepository.markFulfilled(id)
            val missing = fulfillmentRepository.markFulfilled(NarmestelederbehovId(UUID.randomUUID()))
            assertSoftly {
                marked shouldBe MarkFulfilledResult.Marked(id, null)
                missing shouldBe MarkFulfilledResult.Missing
            }
        }

        // An employee can have at most one open behov per organization (uq_nl_behov_active_employee_org).
        val openStatuses = listOf(BehovStatus.BEHOV_CREATED, BehovStatus.DIALOGPORTEN_STATUS_SET_REQUIRES_ATTENTION)
        openStatuses.forEach { openStatus ->
            test("open behov for an employee match person, organization and status $openStatus") {
                val employee = Employee(PersonalIdentificationNumber(faker.fnr()), OrganizationNumber(faker.orgnummer()))
                fun insert(
                    status: BehovStatus,
                    personIdent: String = employee.personIdent.value,
                    organizationNumber: String = employee.organizationNumber.value,
                ) = insertNarmestelederbehov(sykmeldtFnr = personIdent, orgnummer = organizationNumber, behovStatus = status).id
                val open = insert(openStatus)
                BehovStatus.entries
                    .filterNot { it in openStatuses }
                    .forEach { insert(it) }
                insert(BehovStatus.BEHOV_CREATED, personIdent = faker.fnr())
                insert(BehovStatus.BEHOV_CREATED, organizationNumber = faker.orgnummer())

                lifecycleRepository.findOpenFor(employee).map { it.value } shouldBe listOf(open)
            }
        }
        val (newBehovEmployee, newBehovManager) = faker.distinctFnrs(2)
        val (newBehovOrganization, newBehovMainOrganization) = List(2) { faker.orgnummer() }
        val newBehov = NewNarmestelederbehov(
            employee = Employee(PersonalIdentificationNumber(newBehovEmployee), OrganizationNumber(newBehovOrganization)),
            mainOrganizationNumber = newBehovMainOrganization,
            manager = PersonalIdentificationNumber(newBehovManager),
            reason = BehovReason.DEAKTIVERT_LEDER,
            status = BehovStatus.BEHOV_CREATED,
            revokedRelationId = UUID.fromString("00000000-0000-0000-0000-000000000044"),
        )

        test("creates a behov with every column") {
            val result = lifecycleRepository.create(newBehov).shouldBeInstanceOf<CreateBehovResult.Created>()

            assertSoftly(requireNotNull(findStoredNarmestelederbehov(result.id.value))) {
                sykmeldtFnr shouldBe newBehovEmployee
                orgnummer shouldBe newBehovOrganization
                hovedenhetOrgnummer shouldBe newBehovMainOrganization
                narmestelederFnr shouldBe newBehovManager
                behovReason shouldBe BehovReason.DEAKTIVERT_LEDER
                behovStatus shouldBe BehovStatus.BEHOV_CREATED
                avbruttNarmestelederId shouldBe newBehov.revokedRelationId
                dialogId.shouldBeNull()
                fornavn.shouldBeNull()
            }
        }

        test("creates a behov without manager or revoked relation") {
            val result = lifecycleRepository.create(newBehov.copy(manager = null, revokedRelationId = null))
                .shouldBeInstanceOf<CreateBehovResult.Created>()

            assertSoftly(requireNotNull(findStoredNarmestelederbehov(result.id.value))) {
                narmestelederFnr.shouldBeNull()
                avbruttNarmestelederId.shouldBeNull()
            }
        }

        test("reports AlreadyExists without storing when the employee has an open behov in the organization") {
            val existing = lifecycleRepository.create(newBehov).shouldBeInstanceOf<CreateBehovResult.Created>()

            val duplicate = lifecycleRepository.create(newBehov.copy(status = BehovStatus.DIALOGPORTEN_STATUS_SET_REQUIRES_ATTENTION))
            assertSoftly {
                duplicate shouldBe CreateBehovResult.AlreadyExists
                lifecycleRepository.findOpenFor(newBehov.employee) shouldBe listOf(existing.id)
            }
        }

        test("stores exactly one open behov when concurrent creates race") {
            val results = coroutineScope {
                (1..2).map { async { lifecycleRepository.create(newBehov) } }.awaitAll()
            }

            assertSoftly {
                results.count { it is CreateBehovResult.Created } shouldBe 1
                results.count { it == CreateBehovResult.AlreadyExists } shouldBe 1
                lifecycleRepository.findOpenFor(newBehov.employee).size shouldBe 1
            }
        }

        test("creates a behov alongside closed and error behov for the same employee and organization") {
            lifecycleRepository.create(newBehov.copy(status = BehovStatus.ARBEIDSFORHOLD_NOT_FOUND)).shouldBeInstanceOf<CreateBehovResult.Created>()
            val closed = lifecycleRepository.create(newBehov).shouldBeInstanceOf<CreateBehovResult.Created>()
            fulfillmentRepository.markFulfilled(closed.id)

            lifecycleRepository.create(newBehov).shouldBeInstanceOf<CreateBehovResult.Created>()
        }
    })

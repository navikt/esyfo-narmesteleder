package no.nav.syfo.sykmelding.application

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.defaultSendtSykmeldingMessage
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederbehov.application.CreateNarmestelederbehovUseCase
import no.nav.syfo.narmestelederbehov.application.EmployeeIdents
import no.nav.syfo.narmestelederbehov.application.EmployeeIdentsLookupResult
import no.nav.syfo.narmestelederbehov.infrastructure.ExposedDialogDispatchRepository
import no.nav.syfo.narmestelederbehov.infrastructure.ExposedNarmestelederbehovLifecycleRepository
import no.nav.syfo.narmestelederbehov.infrastructure.ExposedNarmestelederbehovReadRepository
import no.nav.syfo.narmestelederbehov.infrastructure.MicrometerNarmestelederbehovCreationMetrics
import no.nav.syfo.narmestelederrelasjon.application.lookup.HasActiveNarmestelederrelasjonUseCase
import no.nav.syfo.narmestelederrelasjon.application.search.NarmestelederrelasjonSearchQuery
import no.nav.syfo.narmestelederrelasjon.infrastructure.ExposedActiveNarmestelederrelasjonRepository
import no.nav.syfo.narmestelederrelasjon.infrastructure.ExposedNarmestelederrelasjonSearchRepository
import no.nav.syfo.narmestelederrelasjon.infrastructure.insertRelation
import no.nav.syfo.sykmelding.infrastructure.ExposedSykmeldingDb
import no.nav.syfo.sykmelding.infrastructure.PostgresSendtSykmeldingNarmestelederBruddRepository
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class SendtSykmeldingOverviewFlowTest :
    FunSpec({
        val employee = PersonalIdentificationNumber(faker.fnr())
        val organization = OrganizationNumber(faker.orgnummer())
        val reconciliation = ExposedDialogDispatchRepository(TestDB.exposedDatabase)
        suspend fun queuedEmployee(): PersonalIdentificationNumber? {
            val now = Instant.now().plusSeconds(20)
            val claim = reconciliation.claim(now, 60.seconds) ?: return null
            return reconciliation.load(claim, now)?.employee?.personIdent
        }
        val handler = SendtSykmeldingHandler(
            createNarmestelederbehov = CreateNarmestelederbehovUseCase(
                repository = ExposedNarmestelederbehovLifecycleRepository(TestDB.exposedDatabase),
                employeeIdents = { ident -> EmployeeIdentsLookupResult.Found(EmployeeIdents(current = ident, all = setOf(ident))) },
                // Employer metadata and the current period make these external lookups unnecessary.
                activeSykmelding = { error("Unexpected sick leave lookup") },
                mainOrganization = { error("Unexpected main organization lookup") },
                metrics = MicrometerNarmestelederbehovCreationMetrics(),
            ),
            sykmeldingService = SykmeldingService(ExposedSykmeldingDb(TestDB.exposedDatabase)),
            // Overview sykmeldinger have no leader answer, so no relation is revoked.
            narmestelederBruddService = NarmestelederBruddService(
                revokeNarmestelederrelasjon = { error("Unexpected revocation") },
                bruddRepository = PostgresSendtSykmeldingNarmestelederBruddRepository(TestDB.exposedDatabase),
            ),
            hasActiveNarmestelederrelasjon = HasActiveNarmestelederrelasjonUseCase(
                ExposedActiveNarmestelederrelasjonRepository(TestDB.exposedDatabase),
            ),
        )
        val openBehovRepository = ExposedNarmestelederbehovReadRepository(TestDB.exposedDatabase)
        val relationSearchRepository = ExposedNarmestelederrelasjonSearchRepository(TestDB.exposedDatabase)
        val activeSickLeaveQuery = NarmestelederrelasjonSearchQuery(
            orgNumber = organization,
            hasActiveSickLeave = true,
            pageSize = 50,
        )

        beforeTest {
            TestDB.clearAllData()
        }
        afterTest {
            TestDB.clearAllData()
        }

        test("sendt sykmelding without a leader answer shows an employee with an active relation only in Aktiv sykmelding") {
            insertOverviewRelation(employee, organization)

            handler.handleOverviewSykmelding(employee, organization)

            assertSoftly {
                relationSearchRepository.search(activeSickLeaveQuery)
                    .map { it.linemanager.employee.nationalIdentificationNumber } shouldBe listOf(employee)
                openBehovRepository.findOpen(organization, Instant.now().minusSeconds(3600), 50) shouldBe emptyList()
                openBehovRepository.countOpen(organization, Instant.now().minusSeconds(3600)) shouldBe 0L
                queuedEmployee() shouldBe null
            }
        }

        test("sendt sykmelding without an active relation shows the employee in Mangler nærmeste leder") {
            handler.handleOverviewSykmelding(employee, organization)

            assertSoftly {
                openBehovRepository.findOpen(organization, Instant.now().minusSeconds(3600), 50)
                    .map { it.employeeIdent } shouldBe listOf(employee)
                relationSearchRepository.search(activeSickLeaveQuery) shouldBe emptyList()
                queuedEmployee() shouldBe employee
            }
        }

        test("an active relation in another organization does not prevent creating behov") {
            insertOverviewRelation(employee, OrganizationNumber(faker.orgnummer()))

            handler.handleOverviewSykmelding(employee, organization)

            assertSoftly {
                openBehovRepository.findOpen(organization, Instant.now().minusSeconds(3600), 50)
                    .map { it.employeeIdent } shouldBe listOf(employee)
                relationSearchRepository.search(activeSickLeaveQuery) shouldBe emptyList()
                queuedEmployee() shouldBe employee
            }
        }

        test("a revoked relation in the same organization does not prevent creating behov") {
            insertOverviewRelation(employee, organization, activeTo = OffsetDateTime.now(ZoneOffset.UTC).minusDays(1))

            handler.handleOverviewSykmelding(employee, organization)

            assertSoftly {
                openBehovRepository.findOpen(organization, Instant.now().minusSeconds(3600), 50)
                    .map { it.employeeIdent } shouldBe listOf(employee)
                relationSearchRepository.search(activeSickLeaveQuery) shouldBe emptyList()
                queuedEmployee() shouldBe employee
            }
        }
    })

private suspend fun SendtSykmeldingHandler.handleOverviewSykmelding(employee: PersonalIdentificationNumber, organization: OrganizationNumber) {
    // Producers omit riktigNarmesteLeder when employment has ended, while the relation can remain active.
    val message = defaultSendtSykmeldingMessage(
        sykmeldingId = UUID.randomUUID().toString(),
        fnr = employee.value,
        orgnummer = organization.value,
        juridiskOrgnummer = faker.orgnummer(),
        sykmeldingsperioder = listOf(
            SykmeldingsperiodeAGDTO(LocalDate.now().minusDays(5), LocalDate.now().plusDays(5)),
        ),
        riktigNarmesteLeder = null,
    )
    handleSykmeldingBatch(listOf(SykmeldingRecord(1, UUID.fromString(message.event.sykmeldingId), message)))
    handleNarmestelederbehov(message)
}

private fun insertOverviewRelation(
    employee: PersonalIdentificationNumber,
    organization: OrganizationNumber,
    activeTo: OffsetDateTime? = null,
) {
    insertRelation(
        employeeIdent = employee.value,
        organizationNumber = organization.value,
        activeFrom = OffsetDateTime.now(ZoneOffset.UTC).minusMonths(1),
        activeTo = activeTo,
        email = "manager@example.com",
        mobile = "90000000",
    )
}

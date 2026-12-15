package no.nav.syfo.narmestelederbehov.application

import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.narmestelederbehov.domain.BehovStatus
import no.nav.syfo.narmestelederbehov.domain.Employee
import no.nav.syfo.narmestelederbehov.domain.NarmestelederbehovId
import no.nav.syfo.platform.application.Step
import no.nav.syfo.platform.application.orStop
import no.nav.syfo.platform.observability.applicationLogger
import no.nav.syfo.platform.observability.logEvent

interface CreateNarmestelederbehovRepository {
    /** Open behov on any of [idents] in the organization. Open statuses are BEHOV_CREATED and DIALOGPORTEN_STATUS_SET_REQUIRES_ATTENTION. */
    suspend fun findOpenFor(idents: EmployeeIdents, organizationNumber: OrganizationNumber): List<NarmestelederbehovId>

    /**
     * Stores [behov]. An open [behov] is not stored when any of [idents] has an open behov in the organization; the
     * result is then [CreateBehovResult.AlreadyExists]. Concurrent creates for the same person and organization see each other.
     */
    suspend fun create(behov: NewNarmestelederbehov, idents: EmployeeIdents): CreateBehovResult
}

/**
 * Stores a new behov when the employee has an active sykmelding and no open behov in the organization on any of the
 * person's fnrs. The behov is stored on the fnr in the command. When PDL cannot give the person's fnrs, only the fnr
 * in the command is used, as before cross-fnr matching.
 * A behov whose main organization cannot be resolved is still stored, with an error status and no dialog.
 */
class CreateNarmestelederbehovUseCase(
    private val repository: CreateNarmestelederbehovRepository,
    private val employeeIdents: EmployeeIdentsLookup,
    private val activeSykmelding: ActiveSykmeldingLookup,
    private val mainOrganization: EmployerMainOrganizationLookup,
    private val metrics: NarmestelederbehovCreationMetrics,
) : CreateNarmestelederbehov {
    override suspend fun execute(command: CreateNarmestelederbehovCommand): CreateNarmestelederbehovResult {
        val idents = employeeIdents.findOrOnly(command.employee.personIdent, EmployeeIdentsFlow.CREATE, metrics::recordEmployeeIdentsFallback)
        ensureNoOpenBehov(idents, command.employee).orStop { return it }
        ensureActiveSykmelding(command, idents).orStop { return it }
        val resolvedMainOrganization = resolveMainOrganization(command).orStop { return it }
        val behov = newBehov(command, resolvedMainOrganization)
        val id = store(behov, idents).orStop { return it }
        return CreateNarmestelederbehovResult.Created(id)
    }

    private suspend fun ensureNoOpenBehov(idents: EmployeeIdents, employee: Employee): CreateStep<Unit> = if (repository.findOpenFor(idents, employee.organizationNumber).isEmpty()) {
        Step.Proceed
    } else {
        Step.Stop(alreadyExists())
    }

    // Dinesykmeldte matches one fnr and moves a re-sent sykmelding to the new fnr, so it is asked with the current one.
    private suspend fun ensureActiveSykmelding(command: CreateNarmestelederbehovCommand, idents: EmployeeIdents): CreateStep<Unit> {
        if (command.sykmeldingKnownActive || activeSykmelding.hasActiveSykmelding(command.employee.copy(personIdent = idents.current))) return Step.Proceed
        metrics.recordSkippedNoActiveSykmelding()
        logger.info(
            "Not inserting narmestelederbehov as there is no active sick leave for employee with" +
                " narmestelederId ${command.revokedRelationId}"
        )
        return Step.Stop(CreateNarmestelederbehovResult.NoActiveSykmelding)
    }

    private suspend fun resolveMainOrganization(command: CreateNarmestelederbehovCommand): CreateStep<ResolvedMainOrganization> = when (val source = command.mainOrganization) {
        is MainOrganizationSource.FromSykmelding -> {
            val reported = source.mainOrganizationNumber
            if (reported == null) {
                metrics.recordStoredWithoutMainOrganization()
                logDegraded(command, StoredDegradedReason.SICK_LEAVE_MAIN_ORG_MISSING)
                Step.Continue(ResolvedMainOrganization.missing(BehovStatus.HOVEDENHET_NOT_FOUND))
            } else {
                Step.Continue(ResolvedMainOrganization.found(reported))
            }
        }

        MainOrganizationSource.FromEmployment -> when (val found = mainOrganization.findMainOrganization(command.employee)) {
            is MainOrganizationResult.Found -> Step.Continue(ResolvedMainOrganization.found(found.mainOrganizationNumber))
            MainOrganizationResult.EmploymentMissing -> {
                metrics.recordStoredWithoutEmployment()
                logDegraded(command, StoredDegradedReason.EMPLOYMENT_MISSING)
                Step.Continue(ResolvedMainOrganization.missing(BehovStatus.ARBEIDSFORHOLD_NOT_FOUND))
            }
            MainOrganizationResult.MainOrganizationMissing -> {
                logDegraded(command, StoredDegradedReason.EMPLOYMENT_MAIN_ORG_MISSING)
                Step.Continue(ResolvedMainOrganization.missing(BehovStatus.HOVEDENHET_NOT_FOUND))
            }
            is MainOrganizationResult.Unavailable -> Step.Stop(CreateNarmestelederbehovResult.UpstreamUnavailable(found.failure))
        }
    }

    private fun newBehov(command: CreateNarmestelederbehovCommand, mainOrganization: ResolvedMainOrganization) = NewNarmestelederbehov(
        employee = command.employee,
        mainOrganizationNumber = mainOrganization.number,
        manager = command.manager,
        reason = command.reason,
        status = mainOrganization.status,
        revokedRelationId = command.revokedRelationId,
    )

    private suspend fun store(behov: NewNarmestelederbehov, idents: EmployeeIdents): CreateStep<NarmestelederbehovId> = when (val created = repository.create(behov, idents)) {
        is CreateBehovResult.Created -> {
            logger.info("Inserted narmestelederbehov with id: ${created.id.value}")
            Step.Continue(created.id)
        }
        CreateBehovResult.AlreadyExists -> Step.Stop(alreadyExists())
    }

    private fun alreadyExists(): CreateNarmestelederbehovResult {
        metrics.recordSkippedAlreadyExists()
        logger.info("Not inserting narmestelederbehov since one already for employee and org")
        return CreateNarmestelederbehovResult.AlreadyExists
    }

    private fun logDegraded(command: CreateNarmestelederbehovCommand, reason: StoredDegradedReason) {
        logger.logEvent(narmestelederbehovStoredDegraded, StoredDegradedDetails(command.source, reason))
    }

    private companion object {
        val logger = applicationLogger(CreateNarmestelederbehovUseCase::class.java)
    }
}

private data class ResolvedMainOrganization(val status: BehovStatus, val number: String) {
    companion object {
        private const val UNKNOWN_MAIN_ORGANIZATION = "UNKNOWN"

        fun found(number: String) = ResolvedMainOrganization(BehovStatus.BEHOV_CREATED, number)

        fun missing(status: BehovStatus) = ResolvedMainOrganization(status, UNKNOWN_MAIN_ORGANIZATION)
    }
}

private typealias CreateStep<T> = Step<T, CreateNarmestelederbehovResult>

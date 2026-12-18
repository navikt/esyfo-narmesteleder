package no.nav.syfo.narmestelederrelasjon.application.revoke

import no.nav.syfo.narmestelederrelasjon.application.ActiveNarmestelederrelasjonRepository
import no.nav.syfo.narmestelederrelasjon.application.NameValidationMetrics
import no.nav.syfo.narmestelederrelasjon.application.PersonDetails
import no.nav.syfo.narmestelederrelasjon.application.PersonLookup
import no.nav.syfo.narmestelederrelasjon.application.PersonLookupResult
import no.nav.syfo.narmestelederrelasjon.application.PublishNarmestelederrelasjonRevocation
import no.nav.syfo.narmestelederrelasjon.application.PublishNarmestelederrelasjonRevocationCommand
import no.nav.syfo.narmestelederrelasjon.application.revocationInitiator
import no.nav.syfo.narmestelederrelasjon.domain.LastNameMatch
import no.nav.syfo.narmestelederrelasjon.domain.matchLastName
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccess
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccessResult
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccessSubject
import no.nav.syfo.platform.application.Step
import no.nav.syfo.platform.application.orStop

class RevokeActiveNarmestelederrelasjonUseCase(
    private val organizationAccess: OrganizationAccess,
    private val personLookup: PersonLookup,
    private val nameValidationMetrics: NameValidationMetrics,
    private val activeRelations: ActiveNarmestelederrelasjonRepository,
    private val personIdents: PersonIdentsLookup,
    private val publisher: PublishNarmestelederrelasjonRevocation,
) {
    suspend fun execute(command: RevokeActiveNarmestelederrelasjonCommand): RevokeActiveNarmestelederrelasjonResult {
        verifyAccess(command).orStop { return it }
        val employee = findEmployee(command).orStop { return it }
        verifyName(employee, command).orStop { return it }
        val relations = activeRelations.findActive(employee.personIdent, command.organizationNumber)
        if (relations.isEmpty()) {
            return RevokeActiveNarmestelederrelasjonResult.NoActiveRelation
        }
        val initiator = initiatorOf(command.accessSubject, employee)
        relations.map { it.employeeIdent }.distinct().forEach { storedEmployeeIdent ->
            publisher.publish(PublishNarmestelederrelasjonRevocationCommand(storedEmployeeIdent, command.organizationNumber, initiator))
        }
        return RevokeActiveNarmestelederrelasjonResult.Revoked(initiator)
    }

    private suspend fun initiatorOf(subject: OrganizationAccessSubject, employee: PersonDetails): RevocationInitiator = when (subject) {
        is OrganizationAccessSubject.LpsSystemUser -> RevocationInitiator.LPS
        is OrganizationAccessSubject.McpDevTool -> subject.actingAs.revocationInitiator()

        is OrganizationAccessSubject.PersonnelManager ->
            if (employee.personIdent in personIdents.findIdents(subject.personIdent)) RevocationInitiator.EMPLOYEE else RevocationInitiator.PERSONNEL_MANAGER
    }

    private suspend fun verifyAccess(command: RevokeActiveNarmestelederrelasjonCommand): RevokeActiveStep<Unit> = when (val access = organizationAccess.evaluate(command.accessSubject, command.organizationNumber)) {
        is OrganizationAccessResult.Granted -> Step.Proceed
        is OrganizationAccessResult.Unavailable -> Step.Stop(RevokeActiveNarmestelederrelasjonResult.UpstreamUnavailable(access.failure))
        is OrganizationAccessResult.Denied -> Step.Stop(RevokeActiveNarmestelederrelasjonResult.AccessDenied(access.reason, command.organizationNumber))
    }

    private suspend fun findEmployee(command: RevokeActiveNarmestelederrelasjonCommand): RevokeActiveStep<PersonDetails> = when (val result = personLookup.find(command.employeeIdent)) {
        is PersonLookupResult.Found -> Step.Continue(result.person)
        PersonLookupResult.NotFound -> Step.Stop(RevokeActiveNarmestelederrelasjonResult.EmployeeNotFound)
        is PersonLookupResult.Unavailable -> Step.Stop(RevokeActiveNarmestelederrelasjonResult.UpstreamUnavailable(result.failure))
    }

    private fun verifyName(employee: PersonDetails, command: RevokeActiveNarmestelederrelasjonCommand): RevokeActiveStep<Unit> {
        val match = employee.name.matchLastName(command.employeeLastName)
        nameValidationMetrics.record(match)
        return when (match) {
            is LastNameMatch.NoMatch -> Step.Stop(RevokeActiveNarmestelederrelasjonResult.EmployeeNameMismatch)
            else -> Step.Proceed
        }
    }
}

private typealias RevokeActiveStep<T> = Step<T, RevokeActiveNarmestelederrelasjonResult>

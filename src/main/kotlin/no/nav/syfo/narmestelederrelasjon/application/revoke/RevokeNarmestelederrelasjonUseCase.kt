package no.nav.syfo.narmestelederrelasjon.application.revoke

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.NarmestelederrelasjonRepository
import no.nav.syfo.narmestelederrelasjon.application.PublishNarmestelederrelasjonRevocation
import no.nav.syfo.narmestelederrelasjon.application.PublishNarmestelederrelasjonRevocationCommand
import no.nav.syfo.narmestelederrelasjon.application.RevocableNarmestelederrelasjon
import no.nav.syfo.narmestelederrelasjon.application.revocationInitiator
import no.nav.syfo.narmestelederrelasjon.application.revoke.RevokeNarmestelederrelasjonResult.NotFound
import no.nav.syfo.narmestelederrelasjon.application.revoke.RevokeNarmestelederrelasjonResult.Reason
import no.nav.syfo.organisasjonstilgang.application.DenialReason
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccess
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccessResult
import no.nav.syfo.organisasjonstilgang.application.OrganizationAccessSubject
import no.nav.syfo.platform.observability.applicationLogger
import java.util.UUID

class RevokeNarmestelederrelasjonUseCase(
    private val repository: NarmestelederrelasjonRepository,
    private val organizationAccess: OrganizationAccess,
    private val personIdents: PersonIdentsLookup,
    private val publisher: PublishNarmestelederrelasjonRevocation,
) {
    suspend fun execute(
        id: UUID,
        accessSubject: OrganizationAccessSubject,
    ): RevokeNarmestelederrelasjonResult {
        val relation = repository.findRevocableById(id)
            ?: return NotFound(Reason.RELATION_NOT_FOUND)

        val initiator = partyInRelation(accessSubject, relation)
            ?: when (val access = organizationAccess.evaluate(accessSubject, relation.organizationNumber)) {
                is OrganizationAccessResult.Granted -> accessSubject.employerInitiator()
                is OrganizationAccessResult.Unavailable -> return RevokeNarmestelederrelasjonResult.UpstreamUnavailable(access.failure)
                is OrganizationAccessResult.Denied -> return accessDenied(id, accessSubject, access.reason)
            }

        if (!relation.isActive) {
            return RevokeNarmestelederrelasjonResult.AlreadyRevoked
        }

        publisher.publish(
            PublishNarmestelederrelasjonRevocationCommand(
                employeeIdent = relation.employeeIdent,
                organizationNumber = relation.organizationNumber,
                initiator = initiator,
            ),
        )
        return RevokeNarmestelederrelasjonResult.Revoked(initiator)
    }

    /** The caller's role in the relation, on the stored fnr or on another fnr of the same person. */
    private suspend fun partyInRelation(
        accessSubject: OrganizationAccessSubject,
        relation: RevocableNarmestelederrelasjon,
    ): RevocationInitiator? = when (accessSubject) {
        is OrganizationAccessSubject.LpsSystemUser -> null
        is OrganizationAccessSubject.McpDevTool -> null

        is OrganizationAccessSubject.PersonnelManager -> relation.partyOf(personIdents.findIdents(accessSubject.personIdent))
    }

    private fun accessDenied(
        id: UUID,
        accessSubject: OrganizationAccessSubject,
        reason: DenialReason,
    ): NotFound {
        if (accessSubject is OrganizationAccessSubject.PersonnelManager) {
            reason.rejectionReason()?.let { rejectionReason ->
                logger.event(
                    revokeAccessRejected,
                    RevokeAccessRejectedDetails(
                        rejectionReason = rejectionReason,
                        narmestelederId = id,
                        principalType = USER_PRINCIPAL_TYPE,
                    ),
                )
            }
        }
        return NotFound(Reason.ACCESS_DENIED, reason)
    }

    private companion object {
        val logger = applicationLogger(RevokeNarmestelederrelasjonUseCase::class.java)

        // Legacy principal_type value. System user rejections are logged by OrganizationAccess.
        const val USER_PRINCIPAL_TYPE = "UserPrincipal"
    }
}

private fun RevocableNarmestelederrelasjon.partyOf(idents: Set<PersonalIdentificationNumber>): RevocationInitiator? = when {
    employeeIdent in idents -> RevocationInitiator.EMPLOYEE
    managerIdent in idents -> RevocationInitiator.LINEMANAGER
    else -> null
}

private fun OrganizationAccessSubject.employerInitiator(): RevocationInitiator = when (this) {
    is OrganizationAccessSubject.PersonnelManager -> RevocationInitiator.PERSONNEL_MANAGER
    is OrganizationAccessSubject.LpsSystemUser -> RevocationInitiator.LPS
    is OrganizationAccessSubject.McpDevTool -> actingAs.revocationInitiator()
}

/** Keeps the legacy rejection_reason values. */
private fun DenialReason.rejectionReason(): String? = when (this) {
    DenialReason.MISSING_ORGANIZATION_ACCESS -> "MISSING_ORG_ACCESS"
    DenialReason.MISSING_RESOURCE_ACCESS -> "MISSING_ALITINN_RESOURCE_ACCESS"
    DenialReason.SYSTEM_USER_REJECTED -> null
}

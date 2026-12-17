package no.nav.syfo.narmestelederrelasjon.application

import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import java.time.Instant
import java.util.UUID

interface ActiveNarmestelederrelasjonRepository {
    /** Active relations stored on any fnr of the person that [employeeIdent] belongs to. */
    suspend fun findActive(employeeIdent: PersonalIdentificationNumber, organizationNumber: OrganizationNumber): List<ActiveNarmestelederrelasjon>
}

data class ActiveNarmestelederrelasjon(
    val id: UUID,
    /** The employee's fnr as stored on the relation; it can differ from the requested fnr after an fnr change. */
    val employeeIdent: PersonalIdentificationNumber,
    val managerIdent: PersonalIdentificationNumber,
    val managerEmail: String,
    val activeFrom: Instant,
)

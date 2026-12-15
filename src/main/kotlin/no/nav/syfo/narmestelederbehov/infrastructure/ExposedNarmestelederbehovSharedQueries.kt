package no.nav.syfo.narmestelederbehov.infrastructure

import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederbehov.domain.NarmestelederbehovId
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select

/** Open behov on any of [fnrs] in the organization. Call inside a transaction. */
internal fun openNarmestelederbehovIds(fnrs: Set<PersonalIdentificationNumber>, organizationNumber: OrganizationNumber): List<NarmestelederbehovId> = NarmestelederbehovTable
    .select(NarmestelederbehovTable.id)
    .where {
        (NarmestelederbehovTable.sykmeldtFnr inList fnrs.map { it.value }) and
            (NarmestelederbehovTable.orgnummer eq organizationNumber.value) and
            (NarmestelederbehovTable.behovStatus inList openNarmestelederbehovStatuses)
    }
    .map { NarmestelederbehovId(it[NarmestelederbehovTable.id]) }

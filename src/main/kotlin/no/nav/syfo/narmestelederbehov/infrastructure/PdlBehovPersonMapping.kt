package no.nav.syfo.narmestelederbehov.infrastructure

import no.nav.syfo.integration.pdl.Ident.Companion.GRUPPE_IDENT_FNR
import no.nav.syfo.integration.pdl.PdlPerson
import no.nav.syfo.integration.pdl.unresolvedFolkeregisteridentFailure
import no.nav.syfo.narmestelederbehov.application.BehovPersonName
import no.nav.syfo.person.application.resolvePersonalIdentificationNumbers
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet.Resolution
import no.nav.syfo.person.domain.RegisteredIdentifier
import no.nav.syfo.platform.upstream.UpstreamResult

/**
 * Succeeds with null when PDL has no name or no folkeregisterident, and fails when PDL does not say which
 * folkeregisterident is current.
 *
 * @throws IllegalArgumentException when a folkeregisterident is malformed.
 */
internal fun PdlPerson.toBehovPersonName(): UpstreamResult<BehovPersonName?> {
    val name = person.navn?.firstOrNull() ?: return UpstreamResult.Success(null)
    val identifiers = identer.filter { it.gruppe == GRUPPE_IDENT_FNR }.map { RegisteredIdentifier(it.ident, it.historisk) }
    return when (val resolution = resolvePersonalIdentificationNumbers(identifiers)) {
        is Resolution.NoIdentifiers -> UpstreamResult.Success(null)
        is Resolution.Unresolved -> unresolvedFolkeregisteridentFailure(resolution.reason.name.lowercase())
        is Resolution.Resolved -> UpstreamResult.Success(BehovPersonName(firstName = name.fornavn, middleName = name.mellomnavn, lastName = name.etternavn))
    }
}

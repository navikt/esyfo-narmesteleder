package no.nav.syfo.narmestelederbehov.infrastructure

import no.nav.syfo.integration.pdl.PdlPerson
import no.nav.syfo.integration.pdl.UnresolvedFolkeregisteridentDetail
import no.nav.syfo.integration.pdl.unresolvedFolkeregisteridentFailure
import no.nav.syfo.narmestelederbehov.application.BehovPersonName
import no.nav.syfo.person.application.resolvePersonalIdentificationNumbers
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet.Resolution
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet.UnresolvedReason
import no.nav.syfo.person.domain.RegisteredIdentifier
import no.nav.syfo.platform.upstream.UpstreamResult

/**
 * Maps a PDL person to a [BehovPersonName], requiring both a registered name and a single current
 * folkeregisterident.
 *
 * Succeeds with `null` when PDL has no name or no folkeregisterident, and fails when PDL does not
 * say which folkeregisterident is current.
 *
 * @throws IllegalArgumentException when a folkeregisterident is malformed.
 */
internal fun PdlPerson.toBehovPersonName(): UpstreamResult<BehovPersonName?> {
    val name = person.navn?.firstOrNull() ?: return UpstreamResult.Success(null)
    val identifiers = folkeregisteridenter().map { RegisteredIdentifier(it.ident, it.historisk) }

    return when (val resolution = resolvePersonalIdentificationNumbers(identifiers)) {
        is Resolution.NoIdentifiers -> UpstreamResult.Success(null)
        is Resolution.Unresolved -> UpstreamResult.Failure(
            unresolvedFolkeregisteridentFailure(resolution.reason.toPdlDetail()),
        )
        is Resolution.Resolved -> UpstreamResult.Success(
            BehovPersonName(
                firstName = name.fornavn,
                middleName = name.mellomnavn,
                lastName = name.etternavn,
            ),
        )
    }
}

private fun UnresolvedReason.toPdlDetail(): UnresolvedFolkeregisteridentDetail = when (this) {
    UnresolvedReason.NO_CURRENT -> UnresolvedFolkeregisteridentDetail.NO_CURRENT
    UnresolvedReason.SEVERAL_CURRENT -> UnresolvedFolkeregisteridentDetail.SEVERAL_CURRENT
}

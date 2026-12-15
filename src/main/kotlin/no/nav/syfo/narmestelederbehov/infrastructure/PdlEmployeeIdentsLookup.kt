package no.nav.syfo.narmestelederbehov.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.integration.pdl.PdlClient
import no.nav.syfo.integration.pdl.UNRESOLVED_FOLKEREGISTERIDENT
import no.nav.syfo.integration.pdl.UnresolvedFolkeregisteridentDetail
import no.nav.syfo.integration.pdl.unresolvedFolkeregisteridentFailure
import no.nav.syfo.narmestelederbehov.application.EmployeeIdents
import no.nav.syfo.narmestelederbehov.application.EmployeeIdentsLookup
import no.nav.syfo.narmestelederbehov.application.EmployeeIdentsLookupResult
import no.nav.syfo.person.application.resolvePersonalIdentificationNumbers
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet.Resolution
import no.nav.syfo.person.domain.RegisteredIdentifier
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.getOrElse

/**
 * Behov fnrs come from team sykmelding and always belong to a person in PDL, so a person PDL does not know, or one
 * without a folkeregisterident, is reported as Unavailable like a PDL failure.
 *
 * @throws IllegalArgumentException when a folkeregisterident is malformed.
 */
class PdlEmployeeIdentsLookup(private val client: PdlClient) : EmployeeIdentsLookup {
    override suspend fun find(employeeIdent: PersonalIdentificationNumber): EmployeeIdentsLookupResult {
        val pdlPerson = client.getPerson(employeeIdent.value).getOrElse { return EmployeeIdentsLookupResult.Unavailable(it) }
        val identifiers = pdlPerson?.folkeregisteridenter().orEmpty().map { RegisteredIdentifier(it.ident, it.historisk) }

        return when (val resolution = resolvePersonalIdentificationNumbers(identifiers)) {
            Resolution.NoIdentifiers -> EmployeeIdentsLookupResult.Unavailable(
                unresolvedFolkeregisteridentFailure(UnresolvedFolkeregisteridentDetail.NONE),
            )
            is Resolution.Unresolved -> EmployeeIdentsLookupResult.Unavailable(
                unresolvedFolkeregisteridentFailure(resolution.reason.toPdlDetail()),
            )
            is Resolution.Resolved -> EmployeeIdentsLookupResult.Found(
                EmployeeIdents(
                    current = resolution.set.current,
                    all = resolution.set.historical + resolution.set.current + employeeIdent,
                ),
            )
        }
    }
}

/** A bounded metric tag for why the fnrs could not be found: PDL answered without a usable ident, or PDL failed. */
internal fun UpstreamFailure.employeeIdentsFallbackReason(): String = if (errors.any { it.code == UNRESOLVED_FOLKEREGISTERIDENT }) "unresolved_ident" else "unavailable"

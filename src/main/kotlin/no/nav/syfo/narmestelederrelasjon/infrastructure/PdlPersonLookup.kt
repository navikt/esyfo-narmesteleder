package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.integration.pdl.Ident.Companion.GRUPPE_IDENT_FNR
import no.nav.syfo.integration.pdl.Navn
import no.nav.syfo.integration.pdl.PdlClient
import no.nav.syfo.integration.pdl.PdlPerson
import no.nav.syfo.integration.pdl.unresolvedFolkeregisteridentFailure
import no.nav.syfo.narmestelederrelasjon.application.PersonDetails
import no.nav.syfo.narmestelederrelasjon.application.PersonLookup
import no.nav.syfo.narmestelederrelasjon.application.PersonLookupResult
import no.nav.syfo.narmestelederrelasjon.domain.PersonNameDetails
import no.nav.syfo.narmestelederrelasjon.domain.RegisteredName
import no.nav.syfo.person.application.resolvePersonalIdentificationNumbers
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet.Resolution
import no.nav.syfo.person.domain.RegisteredIdentifier
import no.nav.syfo.platform.upstream.UpstreamResult
import no.nav.syfo.platform.upstream.getOrElse

class PdlPersonLookup(private val client: PdlClient) : PersonLookup {
    override suspend fun find(personIdent: PersonalIdentificationNumber): PersonLookupResult {
        val pdlPerson = client.getPerson(personIdent.value).getOrElse { return PersonLookupResult.Unavailable(it) }
            ?: return PersonLookupResult.NotFound
        val details = pdlPerson.toPersonDetails().getOrElse { return PersonLookupResult.Unavailable(it) }
            ?: return PersonLookupResult.NotFound
        return PersonLookupResult.Found(details)
    }
}

private fun PdlPerson.toPersonDetails(): UpstreamResult<PersonDetails?> {
    val names = person.navn.orEmpty()
    val currentName = names.firstOrNull() ?: return UpstreamResult.Success(null)
    val identifiers = identer.filter { it.gruppe == GRUPPE_IDENT_FNR }.map { RegisteredIdentifier(it.ident, it.historisk) }
    return when (val resolution = resolvePersonalIdentificationNumbers(identifiers)) {
        is Resolution.NoIdentifiers -> UpstreamResult.Success(null)
        is Resolution.Unresolved -> unresolvedFolkeregisteridentFailure(resolution.reason.name.lowercase())
        is Resolution.Resolved -> UpstreamResult.Success(PersonDetails(resolution.set.current, currentName.toPersonNameDetails(names)))
    }
}

private fun Navn.toPersonNameDetails(registeredNames: List<Navn>) = PersonNameDetails(
    firstName = fornavn,
    middleName = mellomnavn,
    lastName = etternavn,
    registeredNames = registeredNames.map { RegisteredName(it.etternavn, it.mellomnavn) },
)

package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.integration.pdl.Navn
import no.nav.syfo.integration.pdl.PdlClient
import no.nav.syfo.integration.pdl.PdlPerson
import no.nav.syfo.integration.pdl.UnresolvedFolkeregisteridentDetail
import no.nav.syfo.integration.pdl.unresolvedFolkeregisteridentFailure
import no.nav.syfo.narmestelederrelasjon.application.PersonDetails
import no.nav.syfo.narmestelederrelasjon.application.PersonLookup
import no.nav.syfo.narmestelederrelasjon.application.PersonLookupResult
import no.nav.syfo.narmestelederrelasjon.domain.PersonNameDetails
import no.nav.syfo.narmestelederrelasjon.domain.RegisteredName
import no.nav.syfo.person.application.resolvePersonalIdentificationNumbers
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet.Resolution
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet.UnresolvedReason
import no.nav.syfo.person.domain.RegisteredIdentifier
import no.nav.syfo.platform.upstream.getOrElse

class PdlPersonLookup(private val client: PdlClient) : PersonLookup {
    override suspend fun find(personIdent: PersonalIdentificationNumber): PersonLookupResult {
        val pdlPerson = client.getPerson(personIdent.value).getOrElse { return PersonLookupResult.Unavailable(it) }
            ?: return PersonLookupResult.NotFound
        return pdlPerson.toPersonLookupResult()
    }
}

private fun PdlPerson.toPersonLookupResult(): PersonLookupResult {
    val names = person.navn.orEmpty()
    val currentName = names.firstOrNull() ?: return PersonLookupResult.NotFound
    val identifiers = folkeregisteridenter().map { RegisteredIdentifier(it.ident, it.historisk) }

    return when (val resolution = resolvePersonalIdentificationNumbers(identifiers)) {
        is Resolution.NoIdentifiers -> PersonLookupResult.NotFound
        is Resolution.Unresolved -> PersonLookupResult.Unavailable(
            unresolvedFolkeregisteridentFailure(resolution.reason.toPdlDetail()),
        )
        is Resolution.Resolved -> PersonLookupResult.Found(
            PersonDetails(resolution.set.current, currentName.toPersonNameDetails(names)),
        )
    }
}

private fun UnresolvedReason.toPdlDetail(): UnresolvedFolkeregisteridentDetail = when (this) {
    UnresolvedReason.NO_CURRENT -> UnresolvedFolkeregisteridentDetail.NO_CURRENT
    UnresolvedReason.SEVERAL_CURRENT -> UnresolvedFolkeregisteridentDetail.SEVERAL_CURRENT
}

private fun Navn.toPersonNameDetails(registeredNames: List<Navn>) = PersonNameDetails(
    firstName = fornavn,
    middleName = mellomnavn,
    lastName = etternavn,
    registeredNames = registeredNames.map { RegisteredName(it.etternavn, it.mellomnavn) },
)

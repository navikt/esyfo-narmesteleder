package no.nav.syfo.narmestelederrelasjon.application.revoke

import no.nav.syfo.ident.PersonalIdentificationNumber

fun interface PersonIdentsLookup {
    /** Every fnr linked to the same person as [personIdent], always including [personIdent] itself. */
    suspend fun findIdents(personIdent: PersonalIdentificationNumber): Set<PersonalIdentificationNumber>
}

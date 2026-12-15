package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.revoke.PersonIdentsLookup
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.jdbc.Database

class ExposedPersonIdentsLookup(private val database: Database) : PersonIdentsLookup {
    override suspend fun findIdents(personIdent: PersonalIdentificationNumber): Set<PersonalIdentificationNumber> = database.ioTransaction {
        fnrsOfSamePersonAs(personIdent).map(::PersonalIdentificationNumber).toSet() + personIdent
    }
}

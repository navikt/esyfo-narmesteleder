package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahNarmestelederrelasjonRepository
import no.nav.syfo.narmestelederrelasjon.application.leesah.NarmestelederrelasjonUpsert
import no.nav.syfo.person.application.PersonRegistration
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.jdbc.Database

class ExposedLeesahNarmestelederrelasjonRepository(
    private val database: Database,
    private val personRegistration: PersonRegistration,
) : LeesahNarmestelederrelasjonRepository {
    override suspend fun upsertAll(relasjoner: List<NarmestelederrelasjonUpsert>, persons: List<PersonalIdentificationNumber>) {
        database.ioTransaction {
            relasjoner.forEach { NarmestelederTable.upsertRelasjon(it) }
            personRegistration.registerMissing(persons)
        }
    }
}

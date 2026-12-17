package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahNarmestelederrelasjonRepository
import no.nav.syfo.narmestelederrelasjon.application.leesah.NarmestelederrelasjonUpsert
import no.nav.syfo.person.application.PersonRegistration
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.jdbc.Database
import java.sql.Connection

/** Uses READ_COMMITTED, so a batch that registers a person another batch inserts concurrently waits instead of failing with a serialization error. */
class ExposedLeesahNarmestelederrelasjonRepository(
    private val database: Database,
    private val personRegistration: PersonRegistration,
) : LeesahNarmestelederrelasjonRepository {
    override suspend fun upsertAll(relasjoner: List<NarmestelederrelasjonUpsert>, persons: List<PersonalIdentificationNumber>) {
        database.ioTransaction(transactionIsolation = Connection.TRANSACTION_READ_COMMITTED) {
            // Persons first, so every fnr in a relation already has a person when the relation is written.
            personRegistration.registerMissing(persons)
            relasjoner.forEach { NarmestelederTable.upsertRelasjon(it) }
        }
    }
}

package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahMirrorRecord
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahMirrorRepository
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahNarmestelederrelasjonRepository
import no.nav.syfo.narmestelederrelasjon.application.leesah.NarmestelederrelasjonUpsert
import no.nav.syfo.narmestelederrelasjon.application.leesah.involvedPersons
import no.nav.syfo.person.application.PersonRegistration
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.sql.Connection

/** Uses READ_COMMITTED, so a batch that registers a person another batch inserts concurrently waits instead of failing with a serialization error. */
class ExposedLeesahNarmestelederrelasjonRepository(
    private val database: Database,
    private val personRegistration: PersonRegistration,
) : LeesahNarmestelederrelasjonRepository,
    LeesahMirrorRepository {
    override suspend fun upsertAll(relasjoner: List<NarmestelederrelasjonUpsert>, persons: List<PersonalIdentificationNumber>) {
        database.ioTransaction(transactionIsolation = Connection.TRANSACTION_READ_COMMITTED) {
            store(relasjoner, persons)
        }
    }

    override suspend fun mirror(records: List<LeesahMirrorRecord<NarmestelederrelasjonUpsert>>): Int = database.ioTransaction(Connection.TRANSACTION_READ_COMMITTED) {
        // Source keys stay on one partition. Lock in partition order, including tombstone-only batches.
        val fresh = records.groupBy { it.partition }.toSortedMap().flatMap { (partition, batch) ->
            LeesahCheckpoint.insertIgnore {
                it[LeesahCheckpoint.partition] = partition
                it[lastOffset] = -1L
            }
            val previous = LeesahCheckpoint.selectAll().where { LeesahCheckpoint.partition eq partition }
                .forUpdate().single()[LeesahCheckpoint.lastOffset]
            if (batch.last().offset > previous) {
                LeesahCheckpoint.update({ LeesahCheckpoint.partition eq partition }) {
                    it[lastOffset] = batch.last().offset
                }
            }
            batch.filter { it.offset > previous }
        }
        val relations = fresh.mapNotNull { it.relation }
        if (relations.isNotEmpty()) {
            store(relations, relations.involvedPersons())
        }
        fresh.forEach {
            if (it.value == null || it.relation != null) LeesahOutbox.append(it.key, it.value)
        }
        relations.size
    }

    private fun store(relations: List<NarmestelederrelasjonUpsert>, persons: List<PersonalIdentificationNumber>) {
        personRegistration.registerMissing(persons)
        relations.forEach { NarmestelederTable.upsertRelasjon(it) }
    }
}

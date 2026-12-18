package no.nav.syfo.person.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.application.PersonRegistration
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.select
import java.util.UUID

/**
 * Writes in the caller's current Exposed transaction; a non-empty registration fails when there is none.
 *
 * An fnr is known when it has a row in `person_identification`, whichever person it belongs to. An unknown fnr
 * gets a new person with that fnr as its current ident.
 */
class ExposedPersonRegistration : PersonRegistration {
    override fun registerMissing(personIdents: Collection<PersonalIdentificationNumber>) {
        if (personIdents.isEmpty()) {
            return
        }
        // Sorted, and the idents are inserted in the same order, so concurrent batches wait for each other's rows
        // in one order instead of deadlocking.
        val unknown = unknown(personIdents.map(PersonalIdentificationNumber::value).distinct().sorted())
        if (unknown.isEmpty()) {
            return
        }
        val newPersons = insertPendingPersons(unknown.size)
        insertIdents(unknown.zip(newPersons))
        // An fnr that another transaction gave an ident after [unknown] looked it up keeps that owner,
        // so the new person meant for it would stay empty.
        deleteEmptyPersons(newPersons)
    }
}

private fun unknown(fnrs: List<String>): List<String> {
    val known = PersonIdentificationTable
        .select(PersonIdentificationTable.fnr)
        .where { PersonIdentificationTable.fnr inList fnrs }
        .mapTo(HashSet()) { it[PersonIdentificationTable.fnr] }
    return fnrs.filterNot(known::contains)
}

/** The new persons are all alike, so any of them can take any of the fnrs. */
private fun insertPendingPersons(count: Int): List<UUID> = PersonTable.batchInsert(1..count) {
    this[PersonTable.status] = PersonStatus.PENDING.name
}.map { it[PersonTable.id].value }

private fun insertIdents(idents: List<Pair<String, UUID>>) {
    PersonIdentificationTable.batchInsert(idents, ignore = true, shouldReturnGeneratedValues = false) { (fnr, personId) ->
        this[PersonIdentificationTable.fnr] = fnr
        this[PersonIdentificationTable.personId] = personId
    }
}

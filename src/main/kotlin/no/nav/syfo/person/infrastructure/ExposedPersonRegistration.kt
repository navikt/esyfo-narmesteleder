package no.nav.syfo.person.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.application.PersonRegistration
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select

/**
 * Writes in the caller's current Exposed transaction; a non-empty registration fails when there is none.
 *
 * An fnr is known when it has a row in `person_identification`, whichever person it belongs to. An unknown fnr
 * gets a person with that fnr as its current ident. A person row that already has the fnr but no ident, written by
 * code from before the ident register, is reused instead of duplicated.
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
        insertPersons(unknown)
        insertIdents(unknown)
    }
}

private fun unknown(fnrs: List<String>): List<String> {
    val known = PersonIdentificationTable
        .select(PersonIdentificationTable.fnr)
        .where { PersonIdentificationTable.fnr inList fnrs }
        .mapTo(HashSet()) { it[PersonIdentificationTable.fnr] }
    return fnrs.filterNot(known::contains)
}

/** Leaves a person that already has the fnr in `person.fnr` as it is. */
private fun insertPersons(fnrs: List<String>) {
    PersonTable.batchInsert(data = fnrs, ignore = true, shouldReturnGeneratedValues = false) { fnr ->
        this[PersonTable.fnr] = fnr
        this[PersonTable.status] = PersonStatus.PENDING.name
    }
}

/** Ignores an fnr that a concurrent registration gave an ident after [unknown] looked it up. */
private fun insertIdents(fnrs: List<String>) {
    PersonIdentificationTable.insertIgnore(
        PersonTable.select(PersonTable.fnr, PersonTable.id).where { PersonTable.fnr inList fnrs }.orderBy(PersonTable.fnr),
        columns = listOf(PersonIdentificationTable.fnr, PersonIdentificationTable.personId),
    )
}

package no.nav.syfo

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.infrastructure.ExposedPersonRegistration
import no.nav.syfo.person.infrastructure.PersonIdentificationTable
import no.nav.syfo.person.infrastructure.PersonStatus
import no.nav.syfo.person.infrastructure.PersonTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Inserts a person with [fnr] in `person` and as its current ident in `person_identification`, and returns its id.
 * [created] falls back to the database default when null.
 */
internal fun insertPerson(
    fnr: String,
    status: PersonStatus = PersonStatus.ENRICHED,
    firstName: String? = null,
    middleName: String? = null,
    lastName: String? = null,
    birthDate: LocalDate? = null,
    created: OffsetDateTime? = null,
): UUID = transaction(TestDB.exposedDatabase) {
    val personId = PersonTable.insertAndGetId {
        it[PersonTable.fnr] = fnr
        it[PersonTable.status] = status.name
        it[fornavn] = firstName
        it[mellomnavn] = middleName
        it[etternavn] = lastName
        it[foedselsdato] = birthDate
        if (created != null) it[PersonTable.created] = created
    }
    PersonIdentificationTable.insert {
        it[PersonIdentificationTable.fnr] = fnr
        it[PersonIdentificationTable.personId] = personId
    }
    personId.value
}

/**
 * Registers each fnr that is not an ident yet, like the Leesah ingestion does before it writes a relation.
 * Joins the caller's transaction when there is one, so relations can reference the persons in the same transaction.
 */
internal fun registerPersons(vararg fnrs: String) {
    transaction(TestDB.exposedDatabase) {
        ExposedPersonRegistration().registerMissing(fnrs.map(::PersonalIdentificationNumber))
    }
}

/** Gives the person the new fnr [newFnr], like an fnr change in PDL. Its earlier fnr stay its idents, but are no longer current. */
internal fun changeFnr(personId: UUID, newFnr: String) {
    transaction(TestDB.exposedDatabase) {
        PersonIdentificationTable.update({ PersonIdentificationTable.personId eq personId }) {
            it[isCurrent] = false
        }
        PersonIdentificationTable.insert {
            it[fnr] = newFnr
            it[PersonIdentificationTable.personId] = personId
        }
    }
}

/** Leaves the person without idents, like the persons that code from before the ident register writes. */
internal fun removeIdents(personId: UUID) {
    transaction(TestDB.exposedDatabase) {
        PersonIdentificationTable.deleteWhere { PersonIdentificationTable.personId eq personId }
    }
}

package no.nav.syfo

import no.nav.syfo.person.infrastructure.PersonStatus
import no.nav.syfo.person.infrastructure.PersonTable
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

/** Inserts a row in `person` and returns its id; [created] falls back to the database default when null. */
internal fun insertPerson(
    fnr: String,
    status: String = PersonStatus.ENRICHED.name,
    firstName: String? = null,
    middleName: String? = null,
    lastName: String? = null,
    birthDate: LocalDate? = null,
    created: OffsetDateTime? = null,
): UUID = transaction(TestDB.exposedDatabase) {
    PersonTable.insertAndGetId {
        it[PersonTable.fnr] = fnr
        it[PersonTable.status] = status
        it[fornavn] = firstName
        it[mellomnavn] = middleName
        it[etternavn] = lastName
        it[foedselsdato] = birthDate
        if (created != null) it[PersonTable.created] = created
    }.value
}

package no.nav.syfo.person.infrastructure

import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.notExists
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import java.util.UUID

/** Deletes the persons among [ids] that have no ident in `person_identification`, and returns how many it deleted. */
internal fun deleteEmptyPersons(ids: List<UUID>): Int = PersonTable.deleteWhere {
    (PersonTable.id inList ids) and notExists(
        PersonIdentificationTable.select(PersonIdentificationTable.personId).where { PersonIdentificationTable.personId eq PersonTable.id },
    )
}

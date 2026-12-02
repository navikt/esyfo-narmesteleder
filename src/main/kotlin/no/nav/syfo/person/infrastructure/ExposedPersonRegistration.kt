package no.nav.syfo.person.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.application.PersonRegistration
import org.jetbrains.exposed.v1.jdbc.batchInsert

/** Writes in the caller's current Exposed transaction; a non-empty registration fails when there is none. */
class ExposedPersonRegistration : PersonRegistration {
    override fun registerMissing(personIdents: Collection<PersonalIdentificationNumber>) {
        if (personIdents.isEmpty()) {
            return
        }
        PersonTable.batchInsert(data = personIdents, ignore = true, shouldReturnGeneratedValues = false) { person ->
            this[PersonTable.fnr] = person.value
            this[PersonTable.status] = PersonStatus.PENDING.name
        }
    }
}

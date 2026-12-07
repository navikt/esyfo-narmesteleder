package no.nav.syfo.person.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.application.RegisteredPerson
import no.nav.syfo.person.application.RelationPersonRepository
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.statements.UpdateStatement
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Finds persons by their idents in `person_identification`; a person without an ident is not found. */
class ExposedRelationPersonRepository(
    private val database: Database,
) : RelationPersonRepository {
    override suspend fun findPending(limit: Int): List<PersonalIdentificationNumber> = database.ioTransaction {
        (PersonTable innerJoin PersonIdentificationTable)
            .select(PersonIdentificationTable.fnr)
            .where { (PersonTable.status eq PersonStatus.PENDING.name) and (PersonIdentificationTable.isCurrent eq true) }
            .orderBy(PersonTable.created to SortOrder.ASC)
            .limit(limit)
            .map { PersonalIdentificationNumber(it[PersonIdentificationTable.fnr]) }
    }

    override suspend fun saveEnrichment(enriched: Map<PersonalIdentificationNumber, RegisteredPerson>, notFound: Collection<PersonalIdentificationNumber>) {
        if (enriched.isEmpty() && notFound.isEmpty()) {
            return
        }
        database.ioTransaction {
            enriched.forEach { (personIdent, person) ->
                PersonTable.update({ PersonTable.identifiedBy(personIdent) }) {
                    it.setRegisteredDetails(person)
                    it[status] = PersonStatus.ENRICHED.name
                }
            }
            notFound.forEach { personIdent ->
                PersonTable.update({ PersonTable.identifiedBy(personIdent) }) {
                    it[status] = PersonStatus.NOT_FOUND.name
                }
            }
        }
    }

    override suspend fun findExisting(personIdents: Collection<PersonalIdentificationNumber>): List<PersonalIdentificationNumber> = database.ioTransaction {
        PersonIdentificationTable
            .select(PersonIdentificationTable.fnr)
            .where { PersonIdentificationTable.fnr inList personIdents.map(PersonalIdentificationNumber::value) }
            .map { PersonalIdentificationNumber(it[PersonIdentificationTable.fnr]) }
    }

    override suspend fun updateRegisteredDetails(persons: Map<PersonalIdentificationNumber, RegisteredPerson>): Set<PersonalIdentificationNumber> = database.ioTransaction {
        val updatedAt = OffsetDateTime.now(ZoneOffset.UTC)
        persons
            .filter { (personIdent, person) ->
                PersonTable.update({ PersonTable.identifiedBy(personIdent) }) {
                    it.setRegisteredDetails(person)
                    it[updated] = updatedAt
                } > 0
            }
            .keys
    }
}

private fun PersonTable.identifiedBy(personIdent: PersonalIdentificationNumber) = id inSubQuery PersonIdentificationTable
    .select(PersonIdentificationTable.personId)
    .where { PersonIdentificationTable.fnr eq personIdent.value }

private fun UpdateStatement.setRegisteredDetails(person: RegisteredPerson) {
    this[PersonTable.fornavn] = person.firstName
    this[PersonTable.mellomnavn] = person.middleName
    this[PersonTable.etternavn] = person.lastName
    this[PersonTable.foedselsdato] = person.birthDate
}

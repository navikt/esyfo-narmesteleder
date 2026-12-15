package no.nav.syfo.person.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.application.IdentOwnershipSnapshot
import no.nav.syfo.person.application.RegisteredPerson
import no.nav.syfo.person.application.RelationPersonRepository
import no.nav.syfo.person.application.SnapshotWriteResult
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.exists
import org.jetbrains.exposed.v1.core.inList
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
    override suspend fun findPending(limit: Int): List<IdentOwnershipSnapshot> = database.ioTransaction {
        (PersonTable innerJoin PersonIdentificationTable)
            .select(snapshotColumns)
            .where { (PersonTable.status eq PersonStatus.PENDING.name) and (PersonIdentificationTable.isCurrent eq true) }
            .orderBy(PersonTable.created to SortOrder.ASC)
            .limit(limit)
            .map { it.toSnapshot() }
    }

    override suspend fun saveEnrichment(enriched: Map<IdentOwnershipSnapshot, RegisteredPerson>, notFound: Collection<IdentOwnershipSnapshot>): SnapshotWriteResult {
        if (enriched.isEmpty() && notFound.isEmpty()) {
            return SnapshotWriteResult()
        }
        val updates = buildMap {
            enriched.forEach { (snapshot, person) -> put(snapshot, enrichedUpdate(person)) }
            notFound.forEach { snapshot -> put(snapshot, notFoundUpdate) }
        }
        return database.ioTransaction { updateMatching(updates) }
    }

    override suspend fun findExisting(personIdents: Collection<PersonalIdentificationNumber>): List<IdentOwnershipSnapshot> = database.ioTransaction {
        (PersonTable innerJoin PersonIdentificationTable)
            .select(snapshotColumns)
            .where { PersonIdentificationTable.fnr inList personIdents.map(PersonalIdentificationNumber::value) }
            .map { it.toSnapshot() }
    }

    override suspend fun updateRegisteredDetails(persons: Map<IdentOwnershipSnapshot, RegisteredPerson>): SnapshotWriteResult {
        if (persons.isEmpty()) {
            return SnapshotWriteResult()
        }
        val updatedAt = OffsetDateTime.now(ZoneOffset.UTC)
        val updates = persons.mapValues { (_, person) -> registeredDetailsUpdate(person, updatedAt) }
        return database.ioTransaction { updateMatching(updates) }
    }
}

private typealias PersonUpdate = UpdateStatement.() -> Unit

private fun enrichedUpdate(person: RegisteredPerson): PersonUpdate = {
    setRegisteredDetails(person)
    this[PersonTable.status] = PersonStatus.ENRICHED.name
}

private val notFoundUpdate: PersonUpdate = { this[PersonTable.status] = PersonStatus.NOT_FOUND.name }

private fun registeredDetailsUpdate(person: RegisteredPerson, updatedAt: OffsetDateTime): PersonUpdate = {
    setRegisteredDetails(person)
    this[PersonTable.updated] = updatedAt
}

private val snapshotColumns = listOf(PersonIdentificationTable.fnr, PersonTable.id, PersonTable.identEventOffset)

private fun ResultRow.toSnapshot() = IdentOwnershipSnapshot(
    fnr = PersonalIdentificationNumber(this[PersonIdentificationTable.fnr]),
    ownerId = this[PersonTable.id].value,
    identityRevision = this[PersonTable.identEventOffset],
)

/**
 * Applies each update to the snapshot's owner only while the snapshot still matches. Updates run in `person.id` order,
 * the order [ExposedPersonMerge] locks persons in, so the two cannot deadlock. The string order of a UUID matches
 * PostgreSQL's byte order; [java.util.UUID.compareTo] compares signed halves.
 */
private fun updateMatching(updates: Map<IdentOwnershipSnapshot, PersonUpdate>): SnapshotWriteResult {
    val saved = updates.keys
        .sortedWith(compareBy({ it.ownerId.toString() }, { it.fnr.value }))
        .filter { snapshot -> PersonTable.update({ PersonTable.stillMatches(snapshot) }) { updates.getValue(snapshot)(it) } > 0 }
        .mapTo(mutableSetOf()) { it.fnr }
    val notSaved = updates.keys.mapTo(mutableSetOf()) { it.fnr } - saved
    return SnapshotWriteResult(saved = saved, discarded = existingIdents(notSaved))
}

/**
 * Matches the snapshot's owner while it still owns the fnr and has the same identity revision, in one statement.
 * [ExposedPersonMerge] locks every person whose idents it changes and sets its revision, so an update that waits for
 * that lock does not match afterwards. At the default REPEATABLE READ PostgreSQL aborts the waiting update with a
 * serialization failure, and Exposed retries the transaction with a fresh snapshot.
 */
private fun PersonTable.stillMatches(snapshot: IdentOwnershipSnapshot): Op<Boolean> = (id eq snapshot.ownerId) and
    // eq compiles a null value to IS NULL, so a null revision matches only a null revision.
    (identEventOffset eq snapshot.identityRevision) and
    exists(
        PersonIdentificationTable.select(PersonIdentificationTable.fnr).where {
            (PersonIdentificationTable.fnr eq snapshot.fnr.value) and (PersonIdentificationTable.personId eq snapshot.ownerId)
        },
    )

private fun existingIdents(fnrs: Set<PersonalIdentificationNumber>): Set<PersonalIdentificationNumber> {
    if (fnrs.isEmpty()) return emptySet()
    return PersonIdentificationTable.select(PersonIdentificationTable.fnr)
        .where { PersonIdentificationTable.fnr inList fnrs.map(PersonalIdentificationNumber::value) }
        .mapTo(mutableSetOf()) { PersonalIdentificationNumber(it[PersonIdentificationTable.fnr]) }
}

private fun UpdateStatement.setRegisteredDetails(person: RegisteredPerson) {
    this[PersonTable.fornavn] = person.firstName
    this[PersonTable.mellomnavn] = person.middleName
    this[PersonTable.etternavn] = person.lastName
    this[PersonTable.foedselsdato] = person.birthDate
}

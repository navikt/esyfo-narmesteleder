package no.nav.syfo.person.infrastructure

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.application.PersonIdentifierSetEvent
import no.nav.syfo.person.application.PersonMerge
import no.nav.syfo.person.application.PersonMergeResult
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.notExists
import org.jetbrains.exposed.v1.core.statements.insertValue
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.batchUpsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID

internal class ExposedPersonMerge(private val database: Database) : PersonMerge {
    override suspend fun apply(events: List<PersonIdentifierSetEvent>): PersonMergeResult {
        if (events.isEmpty()) return PersonMergeResult()
        val ordered = events.sortedBy { it.offset }
        val batchFnrs = events.flatMapTo(mutableSetOf()) { it.identifiers.fnrs() }
        return database.ioTransaction(Connection.TRANSACTION_READ_COMMITTED) {
            val known = lockKnownOwners(batchFnrs)
            if (known.isEmpty()) return@ioTransaction PersonMergeResult(unknown = events.size)
            ordered.fold(PersonMergeResult()) { counts, event -> applyEvent(event, known, counts) }
        }
    }
}

private fun PersonalIdentificationNumberSet.fnrs(): Set<String> = historical.mapTo(mutableSetOf(current.value), PersonalIdentificationNumber::value)

private fun ownersOf(fnrs: Set<String>) = with(PersonIdentificationTable) {
    select(fnr, personId).where { fnr inList fnrs }.associate { it[fnr] to it[personId].value }
}

private fun lockKnownOwners(fnrs: Set<String>): MutableSet<String> {
    val before = ownersOf(fnrs)
    if (before.isEmpty()) return mutableSetOf()
    val owners = before.values.toSet()
    val locked = PersonTable.select(PersonTable.id).where { PersonTable.id inList owners }
        .orderBy(PersonTable.id).forUpdate().mapTo(mutableSetOf()) { it[PersonTable.id].value }
    // At READ COMMITTED the owners can change during the lock wait. Retry the whole batch
    // rather than extending the lock set out of order.
    if (locked != owners || ownersOf(fnrs) != before) throw PersonOwnershipChangedException()
    return before.keys.toMutableSet()
}

private class PersonOwnershipChangedException : SQLException("Person identification ownership changed while locking the batch")

private fun applyEvent(event: PersonIdentifierSetEvent, known: MutableSet<String>, counts: PersonMergeResult): PersonMergeResult {
    val fnrs = event.identifiers.fnrs()
    if (fnrs.none(known::contains)) return counts.copy(unknown = counts.unknown + 1)
    val affected = affectedPersons(fnrs)
    if (affected.isEmpty()) return counts.copy(unknown = counts.unknown + 1)
    if (affected.mapNotNull { it[PersonTable.identEventOffset] }.any { it >= event.offset }) return counts.copy(stale = counts.stale + 1)

    val current = event.identifiers.current.value
    val owners = affected.map { it[PersonTable.id].value }
    val owned = with(PersonIdentificationTable) {
        select(fnr, isCurrent).where { personId inList owners }.associate { it[fnr] to it[isCurrent] }
    }
    if (owners.size == 1 && owned.keys == fnrs && owned[current] == true) return counts.copy(unchanged = counts.unchanged + 1)

    val target = affected.first()
    val leftovers = owned.keys - fnrs
    for (fnr in leftovers.sorted()) splitOff(fnr, event.offset)
    PersonIdentificationTable.assignIdentifiers(fnrs, current, target[PersonTable.id].value)
    val deleted = if (owners.size == 1) 0 else deleteEmptyPersons(owners.drop(1))
    updateTarget(target, event.offset, split = leftovers.isNotEmpty())
    known.addAll(fnrs)
    return counts.copy(
        applied = counts.applied + 1,
        merges = counts.merges + if (owners.size > 1) 1 else 0,
        splits = counts.splits + if (leftovers.isEmpty()) 0 else 1,
        personsCreated = counts.personsCreated + leftovers.size,
        personsDeleted = counts.personsDeleted + deleted,
    )
}

private fun deleteEmptyPersons(ids: List<UUID>): Int = PersonTable.deleteWhere {
    (PersonTable.id inList ids) and notExists(
        PersonIdentificationTable.select(PersonIdentificationTable.personId).where { PersonIdentificationTable.personId eq PersonTable.id },
    )
}

private fun affectedPersons(fnrs: Set<String>) = PersonTable.select(PersonTable.id, PersonTable.status, PersonTable.identEventOffset)
    .where {
        PersonTable.id inSubQuery PersonIdentificationTable.select(PersonIdentificationTable.personId)
            .where { PersonIdentificationTable.fnr inList fnrs }
    }.orderBy(PersonTable.id).toList()

private fun splitOff(value: String, offset: Long) {
    val newPerson = PersonTable.insertAndGetId {
        it[status] = PersonStatus.PENDING.name
        it[identEventOffset] = offset
    }
    PersonIdentificationTable.update({ PersonIdentificationTable.fnr eq value }) {
        it[personId] = newPerson
        it[isCurrent] = true
    }
}

private fun PersonIdentificationTable.assignIdentifiers(fnrs: Set<String>, current: String, target: UUID) {
    // The unique index on the current ident is immediate, not deferrable.
    update({ (personId eq target) and (isCurrent eq true) and (fnr neq current) }) { it[isCurrent] = false }
    val alreadyAssigned = select(fnr, isCurrent).where { (personId eq target) and (fnr inList fnrs) }
        .filter { it[isCurrent] == (it[fnr] == current) }.map { it[fnr] }
    batchUpsert(
        (fnrs - alreadyAssigned).sorted(),
        fnr,
        onUpdate = {
            it[personId] = insertValue(personId)
            it[isCurrent] = insertValue(isCurrent)
        },
        shouldReturnGeneratedValues = false,
    ) { value ->
        this[fnr] = value
        this[personId] = target
        this[isCurrent] = value == current
    }
}

private fun updateTarget(target: ResultRow, offset: Long, split: Boolean) {
    PersonTable.update({ PersonTable.id eq target[PersonTable.id] }) {
        it[identEventOffset] = offset
        if (split || target[status] != PersonStatus.ENRICHED.name) it[status] = PersonStatus.PENDING.name
        if (split) {
            it[fornavn] = null
            it[mellomnavn] = null
            it[etternavn] = null
            it[foedselsdato] = null
        }
    }
}

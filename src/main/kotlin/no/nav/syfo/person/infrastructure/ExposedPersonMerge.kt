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
import org.jetbrains.exposed.v1.core.statements.insertValue
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.batchUpsert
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
            val locked = lockKnownOwners(batchFnrs)
            if (locked.fnrs.isEmpty()) return@ioTransaction PersonMergeResult(unknown = events.size)
            ordered.fold(PersonMergeResult()) { result, event -> result + mergeEvent(event, locked) }
        }
    }
}

private sealed interface MergeOutcome {
    data object Unknown : MergeOutcome
    data object Stale : MergeOutcome
    data object Unchanged : MergeOutcome
    data class Applied(val merged: Boolean, val splitOff: Int, val deleted: Int) : MergeOutcome
}

private operator fun PersonMergeResult.plus(outcome: MergeOutcome): PersonMergeResult = when (outcome) {
    MergeOutcome.Unknown -> copy(unknown = unknown + 1)
    MergeOutcome.Stale -> copy(stale = stale + 1)
    MergeOutcome.Unchanged -> copy(unchanged = unchanged + 1)
    is MergeOutcome.Applied -> copy(
        applied = applied + 1,
        merges = merges + if (outcome.merged) 1 else 0,
        splits = splits + if (outcome.splitOff > 0) 1 else 0,
        personsCreated = personsCreated + outcome.splitOff,
        personsDeleted = personsDeleted + outcome.deleted,
    )
}

private fun PersonalIdentificationNumberSet.fnrs(): Set<String> = historical.mapTo(mutableSetOf(current.value), PersonalIdentificationNumber::value)

private fun ownersOf(fnrs: Set<String>) = with(PersonIdentificationTable) {
    select(fnr, personId).where { fnr inList fnrs }.associate { it[fnr] to it[personId].value }
}

/** The fnrs and persons this batch has locked; persons it creates are locked by their insert. */
private class LockedBatch(val fnrs: MutableSet<String>, val persons: MutableSet<UUID>)

private fun lockKnownOwners(fnrs: Set<String>): LockedBatch {
    val before = ownersOf(fnrs)
    if (before.isEmpty()) return LockedBatch(mutableSetOf(), mutableSetOf())
    val ownerIds = before.values.toSet()
    val lockedOwnerIds = PersonTable.select(PersonTable.id).where { PersonTable.id inList ownerIds }
        .orderBy(PersonTable.id).forUpdate().mapTo(mutableSetOf()) { it[PersonTable.id].value }
    // At READ COMMITTED the owners can change during the lock wait. Retry the whole batch
    // rather than extending the lock set out of order.
    if (lockedOwnerIds != ownerIds || ownersOf(fnrs) != before) throw PersonOwnershipChangedException()
    return LockedBatch(before.keys.toMutableSet(), lockedOwnerIds)
}

private class PersonOwnershipChangedException : SQLException("Person identification ownership changed during the batch")

/**
 * Follows [PDL's cache recipe](https://pdl-docs.ansatt.nav.no/ekstern/index.html#identitetshendelser_pa_kafka)
 * for `pdl.aktor-v2`, but keeps the oldest person instead of creating a new one for the event.
 * Idents outside the event move to new persons instead of being deleted.
 *
 * An event sharing a fnr with [locked] always has an owner: idents are reassigned, never removed.
 * An owner outside the persons the batch has locked got the event's fnr after the lock, from a registration or
 * another merge. The batch retries with that owner locked, because another merge could change it meanwhile.
 */
private fun mergeEvent(event: PersonIdentifierSetEvent, locked: LockedBatch): MergeOutcome {
    val eventFnrs = event.identifiers.fnrs()
    if (eventFnrs.none(locked.fnrs::contains)) return MergeOutcome.Unknown
    val owners = personsOwningAny(eventFnrs)
    val ownerIds = owners.map { it[PersonTable.id].value }
    if (!locked.persons.containsAll(ownerIds)) throw PersonOwnershipChangedException()
    if (owners.any { it.hasSameOrNewerOffset(event.offset) }) return MergeOutcome.Stale

    val ownersIdents = identsOf(ownerIds)
    val currentFnr = event.identifiers.current.value
    if (owners.size == 1 && ownersIdents.matches(eventFnrs, currentFnr)) return MergeOutcome.Unchanged

    // Owners are ordered by uuidv7 ID, so the first is the oldest.
    val oldest = owners.first()
    val fnrsToSplitOff = ownersIdents.keys - eventFnrs
    for (fnr in fnrsToSplitOff.sorted()) locked.persons += splitOff(fnr, event.offset)
    PersonIdentificationTable.assignIdentifiers(eventFnrs, currentFnr, oldest[PersonTable.id].value, ownerIds)
    val deleted = if (ownerIds.size == 1) 0 else deleteEmptyPersons(ownerIds.drop(1))
    updateOldest(oldest, event.offset, split = fnrsToSplitOff.isNotEmpty())
    locked.fnrs.addAll(eventFnrs)
    return MergeOutcome.Applied(
        merged = owners.size > 1,
        splitOff = fnrsToSplitOff.size,
        deleted = deleted,
    )
}

private fun ResultRow.hasSameOrNewerOffset(offset: Long): Boolean = this[PersonTable.identEventOffset]?.let { it >= offset } ?: false

private fun identsOf(ownerIds: List<UUID>) = with(PersonIdentificationTable) {
    select(fnr, isCurrent).where { personId inList ownerIds }.associate { it[fnr] to it[isCurrent] }
}

private fun Map<String, Boolean>.matches(fnrs: Set<String>, current: String) = keys == fnrs && this[current] == true

private fun personsOwningAny(fnrs: Set<String>) = PersonTable.select(PersonTable.id, PersonTable.status, PersonTable.identEventOffset)
    .where {
        PersonTable.id inSubQuery PersonIdentificationTable.select(PersonIdentificationTable.personId)
            .where { PersonIdentificationTable.fnr inList fnrs }
    }.orderBy(PersonTable.id).toList()

private fun splitOff(value: String, offset: Long): UUID {
    val newPerson = PersonTable.insertAndGetId {
        it[status] = PersonStatus.PENDING.name
        it[identEventOffset] = offset
    }
    PersonIdentificationTable.update({ PersonIdentificationTable.fnr eq value }) {
        it[personId] = newPerson
        it[isCurrent] = true
    }
    return newPerson.value
}

/**
 * Takes idents over only from [owners], the persons this event locked. A registration can commit an ident for one of
 * [fnrs] after the owners were read; that ident keeps its person, and the batch retries with that person locked, so
 * it is merged and deleted instead of left empty.
 */
private fun PersonIdentificationTable.assignIdentifiers(fnrs: Set<String>, current: String, target: UUID, owners: List<UUID>) {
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
        where = { personId inList owners },
        shouldReturnGeneratedValues = false,
    ) { value ->
        this[fnr] = value
        this[personId] = target
        this[isCurrent] = value == current
    }
    if (ownersOf(fnrs).values.any { it != target }) throw PersonOwnershipChangedException()
}

private fun updateOldest(oldest: ResultRow, offset: Long, split: Boolean) {
    PersonTable.update({ PersonTable.id eq oldest[PersonTable.id] }) {
        it[identEventOffset] = offset
        if (split || oldest[status] != PersonStatus.ENRICHED.name) it[status] = PersonStatus.PENDING.name
        if (split) {
            it[fornavn] = null
            it[mellomnavn] = null
            it[etternavn] = null
            it[foedselsdato] = null
        }
    }
}

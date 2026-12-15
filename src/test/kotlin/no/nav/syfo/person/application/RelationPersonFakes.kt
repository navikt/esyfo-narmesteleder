package no.nav.syfo.person.application

import no.nav.syfo.ident.PersonalIdentificationNumber
import java.util.UUID

/** Each fnr is its own person. Writes apply only while the snapshot still matches, like the real repository. */
internal class InMemoryRelationPersonRepository : RelationPersonRepository {
    enum class Status { PENDING, ENRICHED, NOT_FOUND }

    data class Row(val status: Status, val details: RegisteredPerson? = null)

    val rows = linkedMapOf<PersonalIdentificationNumber, Row>()
    private val ownership = mutableMapOf<PersonalIdentificationNumber, IdentOwnershipSnapshot>()
    val findPendingLimits = mutableListOf<Int>()
    var updateRegisteredDetailsCalls = 0

    /** Persons removed from the projection between lookup and update. */
    val disappearBeforeUpdate = mutableSetOf<PersonalIdentificationNumber>()

    fun add(fnr: String, status: Status = Status.PENDING) {
        val ident = PersonalIdentificationNumber(fnr)
        rows[ident] = Row(status)
        ownership[ident] = IdentOwnershipSnapshot(ident, UUID.randomUUID(), identityRevision = null)
    }

    /** Changes the identity revision of the person owning [fnr], like a merge or split read after its snapshot. */
    fun changeIdentity(fnr: String) {
        ownership.computeIfPresent(PersonalIdentificationNumber(fnr)) { _, owner ->
            owner.copy(identityRevision = (owner.identityRevision ?: 0) + 1)
        }
    }

    fun row(fnr: String): Row = rows.getValue(PersonalIdentificationNumber(fnr))

    fun count(status: Status): Int = rows.values.count { it.status == status }

    override suspend fun findPending(limit: Int): List<IdentOwnershipSnapshot> {
        findPendingLimits += limit
        return rows.filterValues { it.status == Status.PENDING }.keys.take(limit).map(ownership::getValue)
    }

    override suspend fun saveEnrichment(enriched: Map<IdentOwnershipSnapshot, RegisteredPerson>, notFound: Collection<IdentOwnershipSnapshot>): SnapshotWriteResult {
        val found = guardedWrite(enriched.keys) { rows[it.fnr] = Row(Status.ENRICHED, enriched.getValue(it)) }
        val missing = guardedWrite(notFound) { rows[it.fnr] = rows.getValue(it.fnr).copy(status = Status.NOT_FOUND) }
        return SnapshotWriteResult(saved = found.saved + missing.saved, discarded = found.discarded + missing.discarded)
    }

    override suspend fun findExisting(personIdents: Collection<PersonalIdentificationNumber>): List<IdentOwnershipSnapshot> = personIdents.filter(rows::containsKey).map(ownership::getValue)

    override suspend fun updateRegisteredDetails(persons: Map<IdentOwnershipSnapshot, RegisteredPerson>): SnapshotWriteResult {
        updateRegisteredDetailsCalls++
        disappearBeforeUpdate.forEach {
            rows.remove(it)
            ownership.remove(it)
        }
        return guardedWrite(persons.keys) { rows[it.fnr] = rows.getValue(it.fnr).copy(details = persons.getValue(it)) }
    }

    private fun guardedWrite(snapshots: Collection<IdentOwnershipSnapshot>, write: (IdentOwnershipSnapshot) -> Unit): SnapshotWriteResult {
        val (matching, changed) = snapshots.filter { it.fnr in ownership }.partition { ownership[it.fnr] == it }
        matching.forEach(write)
        return SnapshotWriteResult(saved = matching.mapTo(mutableSetOf()) { it.fnr }, discarded = changed.mapTo(mutableSetOf()) { it.fnr })
    }
}

internal class FakeBulkPersonLookup(
    private val answer: (List<PersonalIdentificationNumber>) -> Map<PersonalIdentificationNumber, BulkPersonLookupResult> = { emptyMap() },
) : BulkPersonLookup {
    val requests = mutableListOf<List<PersonalIdentificationNumber>>()

    override suspend fun findAll(personIdents: List<PersonalIdentificationNumber>): Map<PersonalIdentificationNumber, BulkPersonLookupResult> {
        requests += personIdents
        return answer(personIdents)
    }
}

internal class RecordingRelationPersonNameUpdateMetrics : RelationPersonNameUpdateMetrics {
    val lookupFailed = mutableListOf<Int>()
    val discarded = mutableListOf<Int>()

    override fun recordLookupFailed(count: Int) {
        lookupFailed += count
    }

    override fun recordDiscarded(count: Int) {
        discarded += count
    }
}

internal fun registeredPerson(firstName: String = "Ola", lastName: String = "Nordmann") = RegisteredPerson(
    firstName = firstName,
    middleName = null,
    lastName = lastName,
    birthDate = null,
)

internal fun found(person: RegisteredPerson = registeredPerson()) = BulkPersonLookupResult.Found(person)

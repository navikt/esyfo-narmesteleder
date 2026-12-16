package no.nav.syfo.person.application

import no.nav.syfo.ident.PersonalIdentificationNumber
import java.util.UUID

/**
 * Persistence for the local `person` table that the person module owns. Persons are found by their fnr idents.
 *
 * Reads return an [IdentOwnershipSnapshot] per fnr. Read it before the person lookup and pass it back unchanged:
 * a write applies only while the fnr still belongs to the same person with the same identity revision, so a
 * lookup result never lands on a person whose idents were merged or split during the lookup.
 */
interface RelationPersonRepository {
    /** Returns the current fnr of up to [limit] persons waiting for enrichment, oldest first. */
    suspend fun findPending(limit: Int): List<IdentOwnershipSnapshot>

    /**
     * Stores the enrichment outcome for a batch of pending persons in one transaction: details and `ENRICHED` for
     * [enriched], only `NOT_FOUND` for [notFound]. Leaves persons whose snapshot no longer matches unchanged.
     */
    suspend fun saveEnrichment(enriched: Map<IdentOwnershipSnapshot, RegisteredPerson>, notFound: Collection<IdentOwnershipSnapshot>): SnapshotWriteResult

    /** Returns the given fnr that are an ident of a person in the table. */
    suspend fun findExisting(personIdents: Collection<PersonalIdentificationNumber>): List<IdentOwnershipSnapshot>

    /** Replaces the registered details of persons whose snapshot still matches, without changing their status. */
    suspend fun updateRegisteredDetails(persons: Map<IdentOwnershipSnapshot, RegisteredPerson>): SnapshotWriteResult
}

/**
 * An fnr with the `person` row that owned it and that person's identity revision when it was read.
 * The revision is the offset of the newest `pdl.aktor-v2` record that changed the person, or null if none has.
 */
data class IdentOwnershipSnapshot(
    val fnr: PersonalIdentificationNumber,
    val ownerId: UUID,
    val identityRevision: Long?,
)

/**
 * The outcome of a guarded write. [discarded] fnr still exist but changed owner or identity revision since the
 * snapshot, so nothing was written for them. An fnr in neither set is no longer an ident in the table.
 */
data class SnapshotWriteResult(
    val saved: Set<PersonalIdentificationNumber> = emptySet(),
    val discarded: Set<PersonalIdentificationNumber> = emptySet(),
)

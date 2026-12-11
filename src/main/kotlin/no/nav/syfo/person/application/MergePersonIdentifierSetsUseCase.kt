package no.nav.syfo.person.application

import no.nav.syfo.person.domain.PersonalIdentificationNumberSet

internal fun interface PersonMerge {
    /** Applies known persons' ident sets in single-partition offset order and commits the batch atomically. */
    suspend fun apply(events: List<PersonIdentifierSetEvent>): PersonMergeResult
}

internal data class PersonIdentifierSetEvent(val identifiers: PersonalIdentificationNumberSet, val offset: Long)

/** Each event is unknown, stale, unchanged or applied. An applied event may be both a merge and a split. */
internal data class PersonMergeResult(
    val unknown: Int = 0,
    val stale: Int = 0,
    val unchanged: Int = 0,
    val applied: Int = 0,
    val merges: Int = 0,
    val splits: Int = 0,
    val personsCreated: Int = 0,
    val personsDeleted: Int = 0,
)

package no.nav.syfo.person.application

import no.nav.syfo.ident.PersonalIdentificationNumber

/** Persistence for the local `person` table that the person module owns. Persons are found by their fnr idents. */
interface RelationPersonRepository {
    /** Returns the current fnr of up to [limit] persons waiting for enrichment, oldest first. */
    suspend fun findPending(limit: Int): List<PersonalIdentificationNumber>

    /** Stores the enrichment outcome for a batch of pending persons in one transaction. */
    suspend fun saveEnrichment(enriched: Map<PersonalIdentificationNumber, RegisteredPerson>, notFound: Collection<PersonalIdentificationNumber>)

    /** Returns the given fnr that are an ident of a person in the table. */
    suspend fun findExisting(personIdents: Collection<PersonalIdentificationNumber>): List<PersonalIdentificationNumber>

    /** Replaces the registered details of existing persons and returns the persons that were updated. */
    suspend fun updateRegisteredDetails(persons: Map<PersonalIdentificationNumber, RegisteredPerson>): Set<PersonalIdentificationNumber>
}

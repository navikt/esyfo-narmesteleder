package no.nav.syfo.person.application

import no.nav.syfo.ident.PersonalIdentificationNumber

/** Registers persons that other modules reference, so the person module stays the only writer of persons. */
fun interface PersonRegistration {
    /**
     * Registers each person that has no ident yet as waiting for enrichment, with the given fnr as its current ident,
     * and leaves known persons untouched. An fnr is known when it is an ident of any person, also when it is no longer the current one.
     * Registering the same fnr again changes nothing.
     *
     * Call it inside the transaction that stores the references, with READ_COMMITTED isolation. The registration
     * runs in that transaction, so it commits and rolls back together with the references.
     */
    fun registerMissing(personIdents: Collection<PersonalIdentificationNumber>)
}

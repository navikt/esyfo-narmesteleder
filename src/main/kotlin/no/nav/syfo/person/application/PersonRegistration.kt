package no.nav.syfo.person.application

import no.nav.syfo.ident.PersonalIdentificationNumber

/** Registers persons that other modules reference, so the person module stays the only writer of persons. */
fun interface PersonRegistration {
    /**
     * Registers each person that is missing as waiting for enrichment and leaves existing persons untouched.
     *
     * Call it inside the transaction that stores the references. The registration runs in that transaction, so it
     * commits and rolls back together with the references.
     */
    fun registerMissing(personIdents: Collection<PersonalIdentificationNumber>)
}

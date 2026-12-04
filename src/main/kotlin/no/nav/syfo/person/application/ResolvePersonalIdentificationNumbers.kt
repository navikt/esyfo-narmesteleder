package no.nav.syfo.person.application

import no.nav.syfo.person.domain.PersonalIdentificationNumberSet
import no.nav.syfo.person.domain.RegisteredIdentifier

/**
 * Published contract for other modules that need the current registered personal identification number.
 */
fun resolvePersonalIdentificationNumbers(
    identifiers: List<RegisteredIdentifier>,
): PersonalIdentificationNumberSet.Resolution = PersonalIdentificationNumberSet.resolve(identifiers)

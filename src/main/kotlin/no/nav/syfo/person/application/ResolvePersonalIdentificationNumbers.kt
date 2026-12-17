package no.nav.syfo.person.application

import no.nav.syfo.person.domain.PersonalIdentificationNumberSet
import no.nav.syfo.person.domain.RegisteredIdentifier

fun resolvePersonalIdentificationNumbers(
    identifiers: List<RegisteredIdentifier>,
): PersonalIdentificationNumberSet.Resolution = PersonalIdentificationNumberSet.resolve(identifiers)

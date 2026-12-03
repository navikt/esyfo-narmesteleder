package no.nav.syfo.person

import no.nav.syfo.person.infrastructure.PersonEnrichmentTaskSettings

data class PersonSettings(
    val enrichmentTask: PersonEnrichmentTaskSettings,
)

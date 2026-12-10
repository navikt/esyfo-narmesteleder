package no.nav.syfo.person

import no.nav.syfo.person.infrastructure.PersonEnrichmentTaskSettings
import no.nav.syfo.person.infrastructure.kafka.PdlAktorConsumerSettings

data class PersonSettings(
    val enrichmentTask: PersonEnrichmentTaskSettings,
    val aktorConsumer: PdlAktorConsumerSettings,
)

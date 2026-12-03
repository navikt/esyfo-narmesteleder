package no.nav.syfo.person.infrastructure

import kotlin.time.Duration

data class PersonEnrichmentTaskSettings(
    val pollingInterval: Duration,
)

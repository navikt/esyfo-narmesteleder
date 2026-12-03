package no.nav.syfo.bootstrap

import io.ktor.server.config.ApplicationConfig
import no.nav.syfo.person.PersonSettings
import no.nav.syfo.person.infrastructure.PersonEnrichmentTaskSettings
import no.nav.syfo.platform.config.duration

internal fun ApplicationConfig.personSettings() = PersonSettings(
    enrichmentTask = PersonEnrichmentTaskSettings(
        pollingInterval = duration("person.enrichmentTask.interval"),
    ),
)

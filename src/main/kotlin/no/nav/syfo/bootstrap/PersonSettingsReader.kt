package no.nav.syfo.bootstrap

import io.ktor.server.config.ApplicationConfig
import no.nav.syfo.person.PersonSettings
import no.nav.syfo.person.infrastructure.PersonEnrichmentTaskSettings
import no.nav.syfo.person.infrastructure.kafka.PdlAktorConsumerSettings
import no.nav.syfo.platform.config.duration
import no.nav.syfo.platform.config.flag
import no.nav.syfo.platform.config.parsed
import no.nav.syfo.platform.config.string

private val autoOffsetResets = setOf("earliest", "latest")

internal fun ApplicationConfig.personSettings() = PersonSettings(
    enrichmentTask = PersonEnrichmentTaskSettings(
        pollingInterval = duration("person.enrichmentTask.interval"),
    ),
    aktorConsumer = PdlAktorConsumerSettings(
        enabled = flag("person.aktorConsumer.enabled"),
        groupId = string("person.aktorConsumer.groupId"),
        autoOffsetReset = parsed("person.aktorConsumer.autoOffsetReset", "is not earliest or latest") { it.takeIf(autoOffsetResets::contains) },
    ),
)

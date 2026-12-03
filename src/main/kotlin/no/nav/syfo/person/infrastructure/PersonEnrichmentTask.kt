package no.nav.syfo.person.infrastructure

import no.nav.syfo.person.application.EnrichPendingRelationPersonsUseCase
import no.nav.syfo.platform.scheduling.ScheduledLeaderTask
import kotlin.time.Duration

class PersonEnrichmentTask(
    private val enrichPendingPersons: EnrichPendingRelationPersonsUseCase,
    pollingInterval: Duration,
) : ScheduledLeaderTask(
    name = PersonEnrichmentTask::class.java.name,
    interval = pollingInterval,
) {
    override suspend fun execute() {
        enrichPendingPersons.execute()
    }
}

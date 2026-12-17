package no.nav.syfo.person.application

import no.nav.esyfo.observability.Event
import no.nav.syfo.person.application.BulkPersonLookupResult.Found
import no.nav.syfo.person.application.BulkPersonLookupResult.NotFound
import no.nav.syfo.platform.observability.applicationEvent
import no.nav.syfo.platform.observability.applicationLogger
import no.nav.syfo.platform.observability.logEvent
import org.slf4j.event.Level

private const val OPERATION = "enrich_relation_persons"

private data class EnrichmentBatchOutcome(
    val pendingCount: Int,
    val enrichedCount: Int,
    val notFoundCount: Int,
    val discardedCount: Int,
) {
    val unchangedCount: Int get() = pendingCount - enrichedCount - notFoundCount - discardedCount
}

private val personEnrichmentBatchCompleted = Event<EnrichmentBatchOutcome>(
    name = "person_enrichment_batch_completed",
    level = Level.INFO,
    message = "Person enrichment batch completed",
    operation = OPERATION,
    fields = mapOf(
        "pending_count" to { it.pendingCount },
        "enriched_count" to { it.enrichedCount },
        "not_found_count" to { it.notFoundCount },
        "discarded_count" to { it.discardedCount },
        "unchanged_count" to { it.unchangedCount },
    ),
)

private val personEnrichmentStalled = applicationEvent<Int>(
    name = "person_enrichment_stalled",
    level = Level.WARN,
    message = "Person enrichment stopped because the batch made no progress",
    operation = OPERATION,
    fields = mapOf("pending_count" to { it }),
)

/** Counts lookup results that were not saved because the person's identity changed during the lookup. */
fun interface PersonEnrichmentMetrics {
    fun recordDiscarded(count: Int)
}

/**
 * Enriches pending persons in the local `person` table from the person register, one batch at a time,
 * until no pending persons remain or a batch makes no progress.
 */
class EnrichPendingRelationPersonsUseCase(
    private val repository: RelationPersonRepository,
    private val personLookup: BulkPersonLookup,
    private val metrics: PersonEnrichmentMetrics,
) {
    suspend fun execute() {
        do {
            val batch = repository.findPending(BATCH_SIZE)
            val madeProgress = batch.isNotEmpty() && enrich(batch)
        } while (madeProgress && batch.size >= BATCH_SIZE)
    }

    /**
     * Enriches one batch and returns whether any person in it was saved. A result is discarded instead when the
     * person's identity changed during the lookup; the person keeps its status and is looked up again later.
     */
    private suspend fun enrich(pending: List<IdentOwnershipSnapshot>): Boolean {
        val results = personLookup.findAll(pending.map(IdentOwnershipSnapshot::fnr))
        val enriched = pending.mapNotNull { snapshot -> (results[snapshot.fnr] as? Found)?.let { snapshot to it.person } }.toMap()
        val notFound = pending.filter { results[it.fnr] is NotFound }
        val written = repository.saveEnrichment(enriched, notFound)
        if (written.discarded.isNotEmpty()) metrics.recordDiscarded(written.discarded.size)

        val outcome = EnrichmentBatchOutcome(
            pendingCount = pending.size,
            enrichedCount = enriched.keys.count { it.fnr in written.saved },
            notFoundCount = notFound.count { it.fnr in written.saved },
            discardedCount = written.discarded.size,
        )
        logger.event(personEnrichmentBatchCompleted, outcome)

        val madeProgress = written.saved.isNotEmpty()
        if (!madeProgress) logger.logEvent(personEnrichmentStalled, pending.size)
        return madeProgress
    }

    companion object {
        private val logger = applicationLogger(EnrichPendingRelationPersonsUseCase::class.java)
        internal const val BATCH_SIZE = 500
    }
}

package no.nav.syfo.person.infrastructure

import io.micrometer.core.instrument.Counter
import no.nav.syfo.person.application.PersonEnrichmentMetrics
import no.nav.syfo.platform.observability.METRICS_NS
import no.nav.syfo.platform.observability.METRICS_REGISTRY

internal const val PERSON_DETAILS_DISCARDED_TOTAL = "${METRICS_NS}_person_details_discarded_total"
internal const val FLOW_ENRICHMENT = "enrichment"
internal const val FLOW_NAVN_V1 = "navn_v1"

class MicrometerPersonEnrichmentMetrics : PersonEnrichmentMetrics {
    override fun recordDiscarded(count: Int) = countDiscardedPersonDetails(FLOW_ENRICHMENT, count)
}

/** Counts PDL lookup results that were not written because the person's identity changed during the lookup. */
internal fun countDiscardedPersonDetails(flow: String, count: Int) {
    if (count <= 0) {
        return
    }

    Counter.builder(PERSON_DETAILS_DISCARDED_TOTAL)
        .description("Counts PDL lookup results that were not written because the person's identity changed during the lookup")
        .tag("flow", flow)
        .register(METRICS_REGISTRY)
        .increment(count.toDouble())
}

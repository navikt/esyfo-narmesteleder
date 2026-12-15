package no.nav.syfo.person.infrastructure

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.platform.observability.METRICS_REGISTRY

class PersonDetailsDiscardedMetricsTest :
    FunSpec({
        val name = "syfo-narmesteleder_person_details_discarded_total"

        beforeTest { METRICS_REGISTRY.find(name).meters().forEach(METRICS_REGISTRY::remove) }

        test("counts discarded lookup results per flow with only a bounded flow label, and no meter for an empty discard") {
            MicrometerPersonEnrichmentMetrics().recordDiscarded(0)
            METRICS_REGISTRY.find(name).meters() shouldBe emptyList()

            MicrometerPersonEnrichmentMetrics().recordDiscarded(3)
            MicrometerRelationPersonNameUpdateMetrics().recordDiscarded(2)

            METRICS_REGISTRY.find(name).counters().associate { counter -> counter.id.tags.associate { it.key to it.value } to counter.count() } shouldBe mapOf(
                mapOf("flow" to "enrichment") to 3.0,
                mapOf("flow" to "navn_v1") to 2.0,
            )
        }
    })

package no.nav.syfo.narmestelederbehov.infrastructure

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import no.nav.syfo.narmestelederbehov.application.LeesahFulfillmentMetrics
import no.nav.syfo.platform.observability.METRICS_NS
import no.nav.syfo.platform.observability.METRICS_REGISTRY
import no.nav.syfo.platform.upstream.UpstreamFailure

const val FULFILL_LINEMANAGER_BY_LEGACY_SYSTEM = "${METRICS_NS}_fulfill_linemanager_requirement_by_legacy_system"
const val FULFILL_BEHOV_FROM_LEESAH_EMPLOYEE_IDENTS_FALLBACK = "${METRICS_NS}_fulfill_behov_from_leesah_employee_idents_fallback"

class MicrometerLeesahFulfillmentMetrics(private val registry: MeterRegistry = METRICS_REGISTRY) : LeesahFulfillmentMetrics {
    private val fulfilledByLegacySystem: Counter = Counter.builder(FULFILL_LINEMANAGER_BY_LEGACY_SYSTEM)
        .description("Counts the number of fulfilled requirements performed by legacy system")
        .register(registry)

    override fun recordFulfilled() = fulfilledByLegacySystem.increment()

    override fun recordEmployeeIdentsFallback(failure: UpstreamFailure) = Counter.builder(FULFILL_BEHOV_FROM_LEESAH_EMPLOYEE_IDENTS_FALLBACK)
        .description("Counts Leesah fulfillments that matched only the event fnr because PDL could not give the employee's fnrs")
        .tag("reason", failure.employeeIdentsFallbackReason())
        .register(registry)
        .increment()
}

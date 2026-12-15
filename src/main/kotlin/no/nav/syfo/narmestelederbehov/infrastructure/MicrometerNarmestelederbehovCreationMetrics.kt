package no.nav.syfo.narmestelederbehov.infrastructure

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import no.nav.syfo.narmestelederbehov.application.NarmestelederbehovCreationMetrics
import no.nav.syfo.platform.observability.METRICS_NS
import no.nav.syfo.platform.observability.METRICS_REGISTRY
import no.nav.syfo.platform.upstream.UpstreamFailure

const val CREATE_BEHOV_SKIPPED_NO_SICKLEAVE = "${METRICS_NS}_create_behov_skipped_no_active_sickleave"
const val CREATE_BEHOV_SKIPPED_HAS_PRE_EXISTING = "${METRICS_NS}_create_behov_skipped_has_pre_existing"
const val NL_BEHOV_STORED_AS_ERROR_NO_MAIN_ORGUNIT = "${METRICS_NS}_nl_behov_stored_as_error_no_main_orgunit"
const val NL_BEHOV_STORED_AS_ARBEIDSFORHOLD_NOT_FOUND = "${METRICS_NS}_nl_behov_stored_as_arbeidsforhold_not_found"
const val CREATE_BEHOV_EMPLOYEE_IDENTS_FALLBACK = "${METRICS_NS}_create_behov_employee_idents_fallback"

class MicrometerNarmestelederbehovCreationMetrics(private val registry: MeterRegistry = METRICS_REGISTRY) : NarmestelederbehovCreationMetrics {
    private val skippedNoActiveSykmelding: Counter = Counter.builder(CREATE_BEHOV_SKIPPED_NO_SICKLEAVE)
        .description("Counts the number of skipped createBehov due to no active sickleave")
        .register(registry)
    private val skippedAlreadyExists: Counter = Counter.builder(CREATE_BEHOV_SKIPPED_HAS_PRE_EXISTING)
        .description("Counts the number of skipped createBehov due to pre-existing entity")
        .register(registry)
    private val storedWithoutMainOrganization: Counter = Counter.builder(NL_BEHOV_STORED_AS_ERROR_NO_MAIN_ORGUNIT)
        .description("Counts the number of nl-behov stored as error due to no main orgunit")
        .register(registry)
    private val storedWithoutEmployment: Counter = Counter.builder(NL_BEHOV_STORED_AS_ARBEIDSFORHOLD_NOT_FOUND)
        .description("Counts the number of nl-behov stored as arbeidsforhold not found")
        .register(registry)

    override fun recordSkippedNoActiveSykmelding() = skippedNoActiveSykmelding.increment()

    override fun recordSkippedAlreadyExists() = skippedAlreadyExists.increment()

    override fun recordStoredWithoutMainOrganization() = storedWithoutMainOrganization.increment()

    override fun recordStoredWithoutEmployment() = storedWithoutEmployment.increment()

    override fun recordEmployeeIdentsFallback(failure: UpstreamFailure) = Counter.builder(CREATE_BEHOV_EMPLOYEE_IDENTS_FALLBACK)
        .description("Counts createBehov that matched only the event fnr because PDL could not give the employee's fnrs")
        .tag("reason", failure.employeeIdentsFallbackReason())
        .register(registry)
        .increment()
}

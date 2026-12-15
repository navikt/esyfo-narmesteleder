package no.nav.syfo.narmestelederbehov.application

import no.nav.syfo.platform.upstream.UpstreamFailure

interface LeesahFulfillmentMetrics {
    fun recordFulfilled()

    /** PDL could not give the person's fnrs, so fulfillment matched only the fnr in the message. */
    fun recordEmployeeIdentsFallback(failure: UpstreamFailure)
}

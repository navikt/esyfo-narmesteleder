package no.nav.syfo.narmestelederbehov.application

import no.nav.syfo.platform.upstream.UpstreamFailure

interface NarmestelederbehovCreationMetrics {
    fun recordSkippedNoActiveSykmelding()

    fun recordSkippedAlreadyExists()

    fun recordStoredWithoutMainOrganization()

    fun recordStoredWithoutEmployment()

    /** PDL could not give the person's fnrs, so creation matched only the fnr in the command. */
    fun recordEmployeeIdentsFallback(failure: UpstreamFailure)
}

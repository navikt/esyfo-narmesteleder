package no.nav.syfo.person.application

interface RelationPersonNameUpdateMetrics {
    fun recordLookupFailed(count: Int)

    /** Records lookup results that were not written because the person's identity changed during the lookup. */
    fun recordDiscarded(count: Int)
}

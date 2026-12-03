package no.nav.syfo.person.application

fun interface RelationPersonNameUpdateMetrics {
    fun recordLookupFailed(count: Int)
}

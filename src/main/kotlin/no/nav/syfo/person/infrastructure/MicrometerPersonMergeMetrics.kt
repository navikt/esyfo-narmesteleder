package no.nav.syfo.person.infrastructure

import io.micrometer.core.instrument.Counter
import no.nav.syfo.person.application.PersonMergeMetrics
import no.nav.syfo.person.application.PersonMergeResult
import no.nav.syfo.platform.observability.METRICS_NS
import no.nav.syfo.platform.observability.METRICS_REGISTRY

internal const val PDL_AKTOR_IDENT_SET_TOTAL = "${METRICS_NS}_pdl_aktor_ident_set_total"
internal const val PDL_AKTOR_PERSON_CHANGE_TOTAL = "${METRICS_NS}_pdl_aktor_person_change_total"

internal class MicrometerPersonMergeMetrics : PersonMergeMetrics {
    override fun record(result: PersonMergeResult) {
        incrementCounter(PDL_AKTOR_IDENT_SET_TOTAL, IDENT_SET_DESCRIPTION, "result", "unknown", result.unknown)
        incrementCounter(PDL_AKTOR_IDENT_SET_TOTAL, IDENT_SET_DESCRIPTION, "result", "stale", result.stale)
        incrementCounter(PDL_AKTOR_IDENT_SET_TOTAL, IDENT_SET_DESCRIPTION, "result", "unchanged", result.unchanged)
        incrementCounter(PDL_AKTOR_IDENT_SET_TOTAL, IDENT_SET_DESCRIPTION, "result", "applied", result.applied)
        incrementCounter(PDL_AKTOR_PERSON_CHANGE_TOTAL, PERSON_CHANGE_DESCRIPTION, "change", "merged", result.merges)
        incrementCounter(PDL_AKTOR_PERSON_CHANGE_TOTAL, PERSON_CHANGE_DESCRIPTION, "change", "split", result.splits)
        incrementCounter(PDL_AKTOR_PERSON_CHANGE_TOTAL, PERSON_CHANGE_DESCRIPTION, "change", "created", result.personsCreated)
        incrementCounter(PDL_AKTOR_PERSON_CHANGE_TOTAL, PERSON_CHANGE_DESCRIPTION, "change", "deleted", result.personsDeleted)
    }
}

internal fun incrementCounter(name: String, description: String, tag: String, value: String, amount: Int) {
    if (amount <= 0) return
    Counter.builder(name).description(description).tag(tag, value).register(METRICS_REGISTRY).increment(amount.toDouble())
}

private const val IDENT_SET_DESCRIPTION = "pdl.aktor-v2 ident sets by what the merge did with them"
private const val PERSON_CHANGE_DESCRIPTION = "pdl.aktor-v2 ident sets that merged or split persons, and persons created and deleted"

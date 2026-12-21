package no.nav.syfo.person.infrastructure.kafka

import no.nav.person.pdl.aktor.v2.Aktor
import no.nav.syfo.person.application.MergePersonIdentifierSetsUseCase
import no.nav.syfo.person.application.PersonIdentifierSetEvent
import no.nav.syfo.person.infrastructure.incrementCounter
import no.nav.syfo.platform.kafka.BatchMessageHandler
import no.nav.syfo.platform.observability.METRICS_NS
import org.apache.kafka.clients.consumer.ConsumerRecord

internal const val PDL_AKTOR_RECORD_TOTAL = "${METRICS_NS}_pdl_aktor_record_total"

/**
 * Applies the identifier sets in one poll batch in a single merge transaction. Tombstones, persons without a
 * folkeregisterident, and sets without exactly one current or with a malformed folkeregisterident are skipped.
 */
internal class PdlAktorRecordHandler(
    private val mergeIdentifierSets: MergePersonIdentifierSetsUseCase,
) : BatchMessageHandler<String, Aktor?> {
    override suspend fun handleBatch(records: List<ConsumerRecord<String, Aktor?>>) {
        val outsidePartitionZero = records.count { it.partition() != 0 }
        if (outsidePartitionZero > 0) {
            throw PdlAktorPartitionsException("$outsidePartitionZero records came from a partition other than 0")
        }
        val parsed = records.map(::parsePdlAktorRecord)
        mergeIdentifierSets.execute(
            parsed.filterIsInstance<ParsedPdlAktorRecord.IdentifierSet>().map { PersonIdentifierSetEvent(it.identifiers, it.offset) },
        )
        parsed.groupingBy(::outcome).eachCount().forEach { (outcome, amount) ->
            incrementCounter(PDL_AKTOR_RECORD_TOTAL, "pdl.aktor-v2 records read, by what they contain", "outcome", outcome, amount)
        }
    }
}

private fun outcome(record: ParsedPdlAktorRecord) = when (record) {
    is ParsedPdlAktorRecord.IdentifierSet -> "identifier_set"
    ParsedPdlAktorRecord.Tombstone -> "tombstone"
    ParsedPdlAktorRecord.NoFolkeregisterident -> "no_folkeregisterident"
    is ParsedPdlAktorRecord.Unresolved -> "unresolved"
    ParsedPdlAktorRecord.InvalidIdentifier -> "invalid_identifier"
}

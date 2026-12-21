package no.nav.syfo.narmestelederrelasjon.application.leesah

import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.platform.observability.applicationEvent
import no.nav.syfo.platform.observability.logEvent
import org.slf4j.LoggerFactory
import org.slf4j.event.Level

private data class NlRegisterRecordInvalidDetails(
    val narmestelederId: String,
    val partition: Int,
    val offset: Long,
    val validationReason: String,
)

private val nlRegisterRecordInvalid = applicationEvent<NlRegisterRecordInvalidDetails>(
    name = "nl_register_record_invalid",
    level = Level.WARN,
    message = "Nearest leader register record failed validation and was skipped",
    fields = mapOf(
        "narmesteleder_id" to { it.narmestelederId },
        "partition" to { it.partition },
        "offset" to { it.offset },
        "validation_reason" to { it.validationReason },
    ),
)

fun interface LeesahNarmestelederrelasjonRepository {
    /** Registers missing persons as pending and upserts the relations, in one transaction. */
    suspend fun upsertAll(relasjoner: List<NarmestelederrelasjonUpsert>, persons: List<PersonalIdentificationNumber>)
}

class LeesahMirrorRecord<T>(
    val partition: Int,
    val offset: Long,
    val key: String,
    val value: String?,
    val relation: T?,
)

fun interface LeesahMirrorRepository {
    /** Advances source progress even for skipped records; returns the number of fresh upserts. */
    suspend fun mirror(records: List<LeesahMirrorRecord<NarmestelederrelasjonUpsert>>): Int
}

/**
 * Stores the valid relations from a batch of Leesah records in the local relation register and
 * registers their persons for enrichment. Invalid records are logged and skipped.
 *
 * Returns the valid records, which are the ones that may be republished.
 */
class PersistNarmestelederrelasjonerFromLeesahUseCase(
    private val repository: LeesahNarmestelederrelasjonRepository,
    private val metrics: NarmestelederRegisterMetrics,
) {
    suspend fun execute(records: List<LeesahNarmestelederrelasjonRecord>): List<LeesahNarmestelederrelasjonRecord> {
        val validRecords = records.filter(::isValid)
        if (validRecords.isEmpty()) {
            return emptyList()
        }

        val relasjoner = validRecords.map { it.relasjon.toValid() }
        repository.upsertAll(relasjoner, relasjoner.involvedPersons())
        metrics.recordUpserted(relasjoner.size)

        return validRecords
    }

    suspend fun mirror(records: List<LeesahMirrorRecord<LeesahNarmestelederrelasjonRecord>>, outbox: LeesahMirrorRepository) {
        val validated = records.map {
            LeesahMirrorRecord(it.partition, it.offset, it.key, it.value, it.relation?.takeIf(::isValid)?.relasjon?.toValid())
        }
        val count = outbox.mirror(validated)
        if (count > 0) metrics.recordUpserted(count)
    }

    private fun isValid(record: LeesahNarmestelederrelasjonRecord): Boolean {
        val validationError = record.relasjon.validationError() ?: return true

        logger.logEvent(
            nlRegisterRecordInvalid,
            NlRegisterRecordInvalidDetails(
                narmestelederId = record.relasjon.narmestelederId.toString(),
                partition = record.partition,
                offset = record.offset,
                validationReason = validationError,
            ),
        )
        metrics.recordInvalid()
        return false
    }

    private fun LeesahNarmestelederrelasjon.toValid() = NarmestelederrelasjonUpsert(
        narmestelederId = narmestelederId,
        sykmeldtFnr = PersonalIdentificationNumber(sykmeldtFnr),
        orgnummer = OrganizationNumber(orgnummer),
        narmestelederFnr = PersonalIdentificationNumber(narmestelederFnr),
        narmestelederTelefonnummer = narmestelederTelefonnummer,
        narmestelederEpost = narmestelederEpost,
        aktivFom = aktivFom,
        aktivTom = aktivTom,
        arbeidsgiverForskutterer = arbeidsgiverForskutterer,
    )

    private fun LeesahNarmestelederrelasjon.validationError(): String? = when {
        !PersonalIdentificationNumber.isValid(sykmeldtFnr) -> "fnr must be exactly 11 digits"
        !OrganizationNumber.isValid(orgnummer) -> "orgnummer must be exactly 9 digits"
        !PersonalIdentificationNumber.isValid(narmestelederFnr) -> "narmesteLederFnr must be exactly 11 digits"
        narmestelederTelefonnummer.length > TEXT_FIELD_MAX_LENGTH -> "narmesteLederTelefonnummer exceeds max length"
        narmestelederEpost.length > TEXT_FIELD_MAX_LENGTH -> "narmesteLederEpost exceeds max length"
        else -> null
    }

    companion object {
        private val logger = LoggerFactory.getLogger(PersistNarmestelederrelasjonerFromLeesahUseCase::class.java)
        private const val TEXT_FIELD_MAX_LENGTH = 255
    }
}

internal fun List<NarmestelederrelasjonUpsert>.involvedPersons(): List<PersonalIdentificationNumber> = flatMap { listOf(it.sykmeldtFnr, it.narmestelederFnr) }.distinct()

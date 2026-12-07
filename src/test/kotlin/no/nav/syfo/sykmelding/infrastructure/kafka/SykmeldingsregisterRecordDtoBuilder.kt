package no.nav.syfo.sykmelding.infrastructure.kafka

import no.nav.syfo.faker
import no.nav.syfo.platform.kafka.jacksonMapper
import no.nav.syfo.sykmelding.application.SENDT_SYKMELDING_TOPIC
import no.nav.syfo.sykmelding.infrastructure.kafka.SykmeldingsregisterRecordDto.Arbeidsgiver
import no.nav.syfo.sykmelding.infrastructure.kafka.SykmeldingsregisterRecordDto.Event
import no.nav.syfo.sykmelding.infrastructure.kafka.SykmeldingsregisterRecordDto.KafkaMetadata
import no.nav.syfo.sykmelding.infrastructure.kafka.SykmeldingsregisterRecordDto.NarmestelederAnswer
import no.nav.syfo.sykmelding.infrastructure.kafka.SykmeldingsregisterRecordDto.Sykmelding
import no.nav.syfo.sykmelding.infrastructure.kafka.SykmeldingsregisterRecordDto.Sykmeldingsperiode
import no.nav.syfo.sykmelding.infrastructure.kafka.SykmeldingsregisterRecordDto.UserAnswers
import org.apache.kafka.clients.consumer.ConsumerRecord
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

val SYKMELDING_ID: UUID = UUID.fromString("5f0c1e2a-3b4c-4d5e-8f60-718293a4b5c6")

fun sykmeldingsregisterRecordDto(
    kafkaMetadataSykmeldingId: UUID = SYKMELDING_ID,
    eventSykmeldingId: UUID = SYKMELDING_ID,
    fnr: String = faker.fnr(),
    arbeidsgiver: Arbeidsgiver? = Arbeidsgiver(orgnummer = faker.orgnummer()),
    sykmeldingsperioder: List<Sykmeldingsperiode?> = listOf(Sykmeldingsperiode(tom = LocalDate.parse("2026-11-20"))),
    svar: String? = null,
    timestamp: OffsetDateTime = OffsetDateTime.parse("2026-11-02T10:15:30+01:00"),
) = SykmeldingsregisterRecordDto(
    kafkaMetadata = KafkaMetadata(sykmeldingId = kafkaMetadataSykmeldingId, fnr = fnr),
    event = Event(
        sykmeldingId = eventSykmeldingId,
        timestamp = timestamp,
        arbeidsgiver = arbeidsgiver,
        brukerSvar = UserAnswers(riktigNarmesteLeder = svar?.let { NarmestelederAnswer(svar = it) }),
    ),
    sykmelding = Sykmelding(sykmeldingsperioder = sykmeldingsperioder),
)

fun SykmeldingsregisterRecordDto.toJson(): String = jacksonMapper().writeValueAsString(this)

fun sykmeldingsregisterRecord(
    partition: Int = 0,
    offset: Long = 0,
    key: String? = SYKMELDING_ID.toString(),
    value: String?,
) = ConsumerRecord<String, String?>(SENDT_SYKMELDING_TOPIC, partition, offset, key, value)

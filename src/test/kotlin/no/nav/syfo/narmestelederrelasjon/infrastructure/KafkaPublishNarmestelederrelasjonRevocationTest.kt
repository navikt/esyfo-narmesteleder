package no.nav.syfo.narmestelederrelasjon.infrastructure

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.test.runTest
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.PublishNarmestelederrelasjonRevocationCommand
import no.nav.syfo.narmestelederrelasjon.application.revoke.RevocationInitiator
import no.nav.syfo.narmestelederrelasjon.infrastructure.kafka.NlAvbrutt
import no.nav.syfo.narmestelederrelasjon.infrastructure.kafka.NlResponse
import no.nav.syfo.narmestelederrelasjon.infrastructure.kafka.NlResponseSource
import no.nav.syfo.narmestelederrelasjon.infrastructure.kafka.SykmeldingNarmestelederProducer
import no.nav.syfo.platform.kafka.localKafkaSettings
import no.nav.syfo.platform.kafka.producerProperties
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.common.serialization.StringSerializer
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class KafkaPublishNarmestelederrelasjonRevocationTest :
    FunSpec({
        val expectedSources = mapOf(
            RevocationInitiator.EMPLOYEE to NlResponseSource.ARBEIDSTAGER_REVOKE,
            RevocationInitiator.LINEMANAGER to NlResponseSource.NARMESTELEDER_REVOKE,
            RevocationInitiator.PERSONNEL_MANAGER to NlResponseSource.PERSONALLEDER_REVOKE,
            RevocationInitiator.LPS to NlResponseSource.LPS_REVOKE,
            RevocationInitiator.EMPLOYEE_SENDT_SYKMELDING to NlResponseSource.ARBEIDSTAGER_SYKMELDING_REVOKE,
            RevocationInitiator.EMPLOYMENT_ENDED to NlResponseSource.ARBEIDSFORHOLD_REVOKE,
        )

        test("maps every initiator to a Kafka source") {
            expectedSources.keys shouldBe RevocationInitiator.entries.toSet()
        }

        test("keeps the established source values for employment-ended and sendt sykmelding revocations") {
            NlResponseSource.ARBEIDSFORHOLD_REVOKE.source shouldBe "narmesteleder-arbeidsforhold"
            // Same value as the kilde stored for a sendt sykmelding brudd; "esyo" is the established spelling.
            NlResponseSource.ARBEIDSTAGER_SYKMELDING_REVOKE.source shouldBe "esyo-narmesteleder.arbeidstager.sykmelding.deaktivert"
        }

        expectedSources.forEach { (initiator, source) ->
            test("publishes the revocation message with Kafka source $source for $initiator") {
                val employee = faker.fnr()
                val organization = faker.orgnummer()
                val producer = RecordingProducer()
                val adapter = KafkaPublishNarmestelederrelasjonRevocation(producer)
                adapter.publish(
                    PublishNarmestelederrelasjonRevocationCommand(
                        PersonalIdentificationNumber(employee),
                        OrganizationNumber(organization),
                        initiator,
                    ),
                )
                producer.sent.count { (message, actualSource) ->
                    message.sykmeldtFnr == employee &&
                        message.orgnummer == organization &&
                        actualSource == source
                } shouldBe 1
                producer.sent.size shouldBe 1
            }
        }

        test("bounds a publish by the producer's max.block.ms and delivery.timeout.ms") {
            val properties = producerProperties(localKafkaSettings(), StringSerializer::class)
            val configured = properties.getProperty(ProducerConfig.MAX_BLOCK_MS_CONFIG).toLong() +
                properties.getProperty(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG).toLong()

            KafkaPublishNarmestelederrelasjonRevocation(RecordingProducer()).maxPublishDuration shouldBe configured.milliseconds
            configured.milliseconds shouldBe 3.minutes
        }

        test("runs the blocking producer off the caller's non-IO dispatcher and waits for it to finish") {
            runTest {
                val callerThread = Thread.currentThread()
                val producer = RecordingProducer()
                val adapter = KafkaPublishNarmestelederrelasjonRevocation(producer)

                adapter.publish(
                    PublishNarmestelederrelasjonRevocationCommand(
                        PersonalIdentificationNumber(faker.fnr()),
                        OrganizationNumber(faker.orgnummer()),
                        RevocationInitiator.EMPLOYMENT_ENDED,
                    ),
                )

                producer.sendThread shouldNotBe null
                producer.sendThread shouldNotBe callerThread
                producer.sent.size shouldBe 1
            }
        }
    })

private class RecordingProducer : SykmeldingNarmestelederProducer {
    val sent = mutableListOf<Pair<NlAvbrutt, NlResponseSource>>()
    var sendThread: Thread? = null

    override fun sendSykmeldingNLRelasjon(sykmeldingNL: NlResponse, source: NlResponseSource) = error("Not used by revoke")

    override fun sendSykmldingNLBrudd(nlAvbrutt: NlAvbrutt, source: NlResponseSource) {
        sendThread = Thread.currentThread()
        sent.add(nlAvbrutt to source)
    }
}

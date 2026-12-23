package no.nav.syfo.narmestelederrelasjon.infrastructure.kafka

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import no.nav.syfo.narmestelederrelasjon.application.leesah.DeliveryResult
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahDelivery
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahPublisher
import no.nav.syfo.narmestelederrelasjon.infrastructure.LeesahOutbox
import no.nav.syfo.narmestelederrelasjon.infrastructure.kafka.NarmestelederLeesahProducer.Companion.NARMESTELEDER_LEESAH_TOPIC
import no.nav.syfo.platform.kafka.KafkaSettings
import no.nav.syfo.platform.kafka.producerProperties
import no.nav.syfo.platform.observability.applicationEvent
import no.nav.syfo.platform.observability.applicationLogger
import no.nav.syfo.platform.observability.logEvent
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.KafkaException
import org.apache.kafka.common.errors.InvalidProducerEpochException
import org.apache.kafka.common.errors.ProducerFencedException
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.slf4j.event.Level
import java.time.Duration
import java.util.concurrent.ExecutionException

internal class KafkaLeesahPublisher(private val settings: KafkaSettings) : LeesahPublisher {
    private val logger = applicationLogger(javaClass)

    override suspend fun publish(delivery: LeesahDelivery, stillOwned: suspend () -> Boolean): DeliveryResult? = try {
        val producer = KafkaProducer<String, ByteArray?>(properties(delivery.partition))
        try {
            runInterruptible(Dispatchers.IO) {
                producer.initTransactions()
                check(producer.partitionsFor(NARMESTELEDER_LEESAH_TOPIC).size == LeesahOutbox.PARTITIONS) {
                    "Leesah partition count changed; stop and verify key routing"
                }
            }
            // Never refresh a fenced producer from a cached claim. A delayed initializer must recheck ownership too.
            if (!stillOwned()) {
                null
            } else {
                runInterruptible(Dispatchers.IO) {
                    producer.beginTransaction()
                    producer.send(ProducerRecord(NARMESTELEDER_LEESAH_TOPIC, delivery.partition, delivery.key, delivery.payload)).get()
                    producer.commitTransaction()
                    DeliveryResult.SENT
                }
            }
        } finally {
            producer.close(Duration.ZERO)
        }
    } catch (e: KafkaException) {
        failure(e)
    } catch (e: ExecutionException) {
        failure(e)
    }

    private fun properties(partition: Int) = producerProperties(settings, ByteArraySerializer::class).apply {
        put(ProducerConfig.TRANSACTIONAL_ID_CONFIG, "${settings.leesahTransactionalIdPrefix}-$partition")
        put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true")
        put(ProducerConfig.MAX_BLOCK_MS_CONFIG, "10000")
        put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, "10000")
        put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "30000")
    }

    private fun failure(error: Throwable): DeliveryResult {
        val fenced = generateSequence(error) { it.cause }.take(8).any {
            it is ProducerFencedException || it is InvalidProducerEpochException
        }
        val result = if (fenced) DeliveryResult.FENCED else DeliveryResult.UNKNOWN
        logger.logEvent(publishFailed, result, cause = error)
        return result
    }
}

private val publishFailed = applicationEvent<DeliveryResult>(
    name = "leesah_outbox_publish_failed",
    level = Level.WARN,
    message = "Leesah outbox publication was not confirmed",
    upstream = "kafka",
    fields = mapOf("reason" to { it.name }),
)

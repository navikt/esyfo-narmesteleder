package no.nav.syfo.person.infrastructure.kafka

import io.confluent.kafka.serializers.KafkaAvroDeserializer
import no.nav.person.pdl.aktor.v2.Aktor
import no.nav.syfo.platform.kafka.BatchMessageHandler
import no.nav.syfo.platform.kafka.ConsumerRunner
import no.nav.syfo.platform.kafka.KafkaListener
import no.nav.syfo.platform.kafka.KafkaSettings
import no.nav.syfo.platform.kafka.avroConsumerProperties
import org.apache.kafka.clients.consumer.Consumer
import org.apache.kafka.clients.consumer.ConsumerConfig
import java.util.Properties

/**
 * Reads every person's identifiers from `pdl.aktor-v2`.
 *
 * A record that cannot be deserialized is not skipped: [ConsumerRunner] restarts from the last commit and
 * polls it again. Every pod joins the consumer group without leader election; the topic has one partition,
 * so Kafka assigns it to one pod. After every rebalance each pod checks that the topic still has one partition,
 * and stops for good otherwise.
 */
class PdlAktorConsumer(
    consumerFactory: () -> Consumer<String, Aktor?>,
    handler: BatchMessageHandler<String, Aktor?>,
) : KafkaListener {
    private val runner = ConsumerRunner(
        consumerFactory = consumerFactory,
        topics = listOf(PDL_AKTOR_TOPIC),
        handler = handler,
        coroutineName = "pdl-aktor",
        isFatal = { ConsumerRunner.isFatalByDefault(it) || it.causedByPartitionCount() },
        onPartitionsAssigned = ::requireSinglePartition,
    )

    override fun listen() = runner.start()

    override suspend fun stop() = runner.close()

    companion object {
        const val PDL_AKTOR_TOPIC = "pdl.aktor-v2"
        private const val MAX_POLL_RECORDS = "500"

        /** The key is the aktør-ID, Avro-encoded as a string, so [KafkaAvroDeserializer] gives it as a [String]. */
        fun kafkaConsumerProperties(env: KafkaSettings, settings: PdlAktorConsumerSettings): Properties = avroConsumerProperties(
            groupId = settings.groupId,
            env = env,
        ).apply {
            put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, KafkaAvroDeserializer::class.java)
            put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, settings.autoOffsetReset)
            put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, MAX_POLL_RECORDS)
            // PDL publishes with a transactional producer; records of an aborted transaction must never be applied.
            put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed")
        }
    }
}

// listTopics() asks the broker; partitionsFor() can answer from metadata cached before the topic got more partitions.
private fun requireSinglePartition(consumer: Consumer<*, *>) {
    val partitions = consumer.listTopics()[PdlAktorConsumer.PDL_AKTOR_TOPIC]?.size ?: 0
    if (partitions != 1) throw PdlAktorPartitionsException("${PdlAktorConsumer.PDL_AKTOR_TOPIC} has $partitions partitions, not 1")
}

// Kafka wraps what the rebalance listener throws; the depth bound guards against a cause cycle.
private fun Throwable.causedByPartitionCount() = generateSequence(this, Throwable::cause).take(10).any { it is PdlAktorPartitionsException }

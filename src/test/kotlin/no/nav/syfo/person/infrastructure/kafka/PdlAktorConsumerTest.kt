package no.nav.syfo.person.infrastructure.kafka

import ch.qos.logback.classic.Level
import io.confluent.kafka.schemaregistry.testutil.MockSchemaRegistry
import io.confluent.kafka.serializers.AbstractKafkaSchemaSerDeConfig
import io.confluent.kafka.serializers.KafkaAvroSerializer
import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.person.pdl.aktor.v2.Aktor
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.infrastructure.kafka.PdlAktorConsumer.Companion.PDL_AKTOR_TOPIC
import no.nav.syfo.platform.kafka.ConsumerRunner
import no.nav.syfo.platform.kafka.localKafkaSettings
import no.nav.syfo.platform.observability.withProductionLogs
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.MockConsumer
import org.apache.kafka.clients.consumer.OffsetAndMetadata
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.errors.RecordDeserializationException
import org.apache.kafka.common.errors.SerializationException
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.record.TimestampType
import org.apache.kafka.common.serialization.Deserializer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import no.nav.person.pdl.aktor.v2.Type as IdentType

class PdlAktorConsumerTest :
    FunSpec({
        test("the consumer reads the Avro string key as a String and an ident type PDL adds later as UKJENT") {
            val scope = "pdl-aktor-${UUID.randomUUID()}"
            val registry = mapOf(AbstractKafkaSchemaSerDeConfig.SCHEMA_REGISTRY_URL_CONFIG to "mock://$scope")
            val consumerConfigs = PdlAktorConsumer.kafkaConsumerProperties(localKafkaSettings(), SETTINGS)
                .entries.associate { (key, value) -> key.toString() to value } + registry
            val keyDeserializer = consumerConfigs.deserializer(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, isKey = true)
            val valueDeserializer = consumerConfigs.deserializer(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, isKey = false)
            val keySerializer = KafkaAvroSerializer().apply { configure(registry, true) }
            val valueSerializer = KafkaAvroSerializer().apply { configure(registry, false) }
            val fnr = faker.fnr()
            val written = pdlAktor(
                pdlIdentifikator(fnr, "FOLKEREGISTERIDENT", current = true),
                pdlIdentifikator(faker.fnr(), NEW_PDL_IDENT_TYPE, current = true),
            )

            try {
                val key = keyDeserializer.deserialize(PDL_AKTOR_TOPIC, keySerializer.serialize(PDL_AKTOR_TOPIC, AKTOR_ID))
                val value = valueDeserializer.deserialize(PDL_AKTOR_TOPIC, valueSerializer.serialize(PDL_AKTOR_TOPIC, written))

                val aktor = value.shouldBeInstanceOf<Aktor>()
                assertSoftly {
                    key.shouldBeInstanceOf<String>() shouldBe AKTOR_ID
                    aktor.identifikatorer.map { it.type } shouldBe listOf(IdentType.FOLKEREGISTERIDENT, IdentType.UKJENT)
                    parsePdlAktorRecord(ConsumerRecord(PDL_AKTOR_TOPIC, 0, 0L, AKTOR_ID, aktor))
                        .shouldBeInstanceOf<ParsedPdlAktorRecord.IdentifierSet>()
                        .identifiers.current shouldBe PersonalIdentificationNumber(fnr)
                }
            } finally {
                MockSchemaRegistry.dropScope(scope)
            }
        }

        test("a record that cannot be deserialized is polled again, without committing past it or logging its idents") {
            val fnr = faker.fnr()
            val partition = TopicPartition(PDL_AKTOR_TOPIC, 0)
            val groupOffsets = ConcurrentHashMap<TopicPartition, OffsetAndMetadata>()
            val consumers = CopyOnWriteArrayList<RecordingConsumer>()
            val handledOffsets = CopyOnWriteArrayList<Long>()
            val committed = CountDownLatch(1)
            val aktorConsumer = PdlAktorConsumer(
                consumerFactory = {
                    RecordingConsumer(groupOffsets, committed).also { consumer ->
                        if (consumers.isEmpty()) {
                            consumer.setPollException(undecodableRecord(partition, offset = 0L, message = "cannot deserialize $fnr"))
                        } else {
                            // Like Kafka, the next consumer resumes from the group's committed offset.
                            val resumeAt = groupOffsets[partition]?.offset() ?: 0L
                            consumer.deliver(ConsumerRecord(PDL_AKTOR_TOPIC, 0, resumeAt, AKTOR_ID, Aktor(emptyList())))
                        }
                        consumers += consumer
                    }
                },
                handler = { records -> handledOffsets += records.map { it.offset() } },
            )

            withProductionLogs(ConsumerRunner::class.java, Level.INFO) { logs ->
                try {
                    aktorConsumer.listen()
                    committed.await(5, TimeUnit.SECONDS) shouldBe true
                } finally {
                    aktorConsumer.stop()
                }

                assertSoftly {
                    logs.logs.count { it.fields["event_type"] == "kafka_consumer_restarted" } shouldBe 1
                    logs.logs.none { it.serialized.contains(fnr) } shouldBe true
                }
            }

            assertSoftly {
                consumers.first().committedOffsets shouldBe emptyMap()
                handledOffsets shouldBe listOf(0L)
                groupOffsets[partition]?.offset() shouldBe 1L
            }
        }
    })

private val SETTINGS = PdlAktorConsumerSettings(enabled = true, groupId = "esyfo-narmesteleder-pdl-aktor-v2", autoOffsetReset = "earliest")

private val AKTOR_ID = "0".repeat(12) + "1"

private const val NEW_PDL_IDENT_TYPE = "NY_IDENTTYPE"

// PDL's schema (AktorV2.avdl in navikt/pdl) with an ident type that our copy does not know.
private val pdlSchemaWithNewIdentType: Schema = Schema.Parser().parse(
    """
    {"type": "record", "name": "Aktor", "namespace": "no.nav.person.pdl.aktor.v2", "fields": [
      {"name": "identifikatorer", "type": {"type": "array", "items": {"type": "record", "name": "Identifikator", "fields": [
        {"name": "idnummer", "type": "string"},
        {"name": "type", "type": {"type": "enum", "name": "Type", "symbols": ["FOLKEREGISTERIDENT", "AKTORID", "NPID", "$NEW_PDL_IDENT_TYPE"]}},
        {"name": "gjeldende", "type": "boolean"}
      ]}}}
    ]}
    """.trimIndent(),
)

private fun pdlAktor(vararg identifikatorer: GenericData.Record) = GenericData.Record(pdlSchemaWithNewIdentType).apply {
    put("identifikatorer", identifikatorer.toList())
}

private fun pdlIdentifikator(idnummer: String, type: String, current: Boolean): GenericData.Record {
    val schema = pdlSchemaWithNewIdentType.getField("identifikatorer").schema().elementType
    return GenericData.Record(schema).apply {
        put("idnummer", idnummer)
        put("type", GenericData.EnumSymbol(schema.getField("type").schema(), type))
        put("gjeldende", current)
    }
}

@Suppress("UNCHECKED_CAST")
private fun Map<String, Any>.deserializer(classConfig: String, isKey: Boolean): Deserializer<Any?> {
    val deserializer = (getValue(classConfig) as Class<*>).getDeclaredConstructor().newInstance() as Deserializer<Any?>
    deserializer.configure(this, isKey)
    return deserializer
}

private fun undecodableRecord(partition: TopicPartition, offset: Long, message: String) = RecordDeserializationException(
    RecordDeserializationException.DeserializationExceptionOrigin.VALUE,
    partition,
    offset,
    0L,
    TimestampType.NO_TIMESTAMP_TYPE,
    null,
    null,
    RecordHeaders(),
    message,
    SerializationException(message),
)

private class RecordingConsumer(
    private val groupOffsets: MutableMap<TopicPartition, OffsetAndMetadata>,
    private val committed: CountDownLatch,
) : MockConsumer<String, Aktor?>("earliest") {
    val committedOffsets: MutableMap<TopicPartition, OffsetAndMetadata> = ConcurrentHashMap()

    fun deliver(record: ConsumerRecord<String, Aktor?>) {
        val partition = TopicPartition(record.topic(), record.partition())
        schedulePollTask {
            rebalance(listOf(partition))
            updateBeginningOffsets(mapOf(partition to 0L))
            addRecord(record)
        }
    }

    override fun commitSync(offsets: Map<TopicPartition, OffsetAndMetadata>) {
        committedOffsets.putAll(offsets)
        groupOffsets.putAll(offsets)
        super.commitSync(offsets)
        committed.countDown()
    }
}

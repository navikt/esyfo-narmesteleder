package no.nav.syfo.person.infrastructure.kafka

import ch.qos.logback.classic.Level
import io.confluent.kafka.schemaregistry.testutil.MockSchemaRegistry
import io.confluent.kafka.serializers.AbstractKafkaSchemaSerDeConfig
import io.confluent.kafka.serializers.KafkaAvroSerializer
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.person.pdl.aktor.v2.Aktor
import no.nav.person.pdl.aktor.v2.Identifikator
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.application.MergePersonIdentifierSetsUseCase
import no.nav.syfo.person.application.PersonIdentifierSetEvent
import no.nav.syfo.person.application.PersonMerge
import no.nav.syfo.person.application.PersonMergeResult
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet
import no.nav.syfo.person.domain.RegisteredIdentifier
import no.nav.syfo.person.infrastructure.MicrometerPersonMergeMetrics
import no.nav.syfo.person.infrastructure.PDL_AKTOR_IDENT_SET_TOTAL
import no.nav.syfo.person.infrastructure.PDL_AKTOR_PERSON_CHANGE_TOTAL
import no.nav.syfo.person.infrastructure.kafka.PdlAktorConsumer.Companion.PDL_AKTOR_TOPIC
import no.nav.syfo.platform.kafka.ConsumerRunner
import no.nav.syfo.platform.kafka.localKafkaSettings
import no.nav.syfo.platform.observability.METRICS_REGISTRY
import no.nav.syfo.platform.observability.withProductionLogs
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.ConsumerRecords
import org.apache.kafka.clients.consumer.MockConsumer
import org.apache.kafka.clients.consumer.OffsetAndMetadata
import org.apache.kafka.common.KafkaException
import org.apache.kafka.common.PartitionInfo
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.errors.RecordDeserializationException
import org.apache.kafka.common.errors.SerializationException
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.record.TimestampType
import org.apache.kafka.common.serialization.Deserializer
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import no.nav.person.pdl.aktor.v2.Type as IdentType

class PdlAktorConsumerTest :
    FunSpec({
        beforeTest { clearPdlAktorMetrics() }

        test("passes identifier sets with their offsets to the merge, skips the rest and counts every outcome afterwards") {
            val withHistory = identifierSet(faker.fnr(), faker.fnr())
            val single = identifierSet(faker.fnr())
            val merge = FakePersonMerge(
                PersonMergeResult(unknown = 1, stale = 2, unchanged = 3, applied = 4, merges = 5, splits = 6, personsCreated = 7, personsDeleted = 8),
            )

            handler(merge).handleBatch(
                listOf(
                    aktorRecord(10L, withHistory.toAktor()),
                    aktorRecord(11L, null),
                    aktorRecord(12L, Aktor(listOf(identifikator(AKTOR_ID, IdentType.AKTORID, current = true)))),
                    aktorRecord(13L, Aktor(listOf(folkeregisterident(faker.fnr(), current = true), folkeregisterident(faker.fnr(), current = true)))),
                    aktorRecord(14L, Aktor(listOf(folkeregisterident("123", current = true)))),
                    aktorRecord(15L, single.toAktor()),
                ),
            )

            assertSoftly {
                merge.batches shouldBe listOf(listOf(PersonIdentifierSetEvent(withHistory, 10L), PersonIdentifierSetEvent(single, 15L)))
                counts(PDL_AKTOR_RECORD_TOTAL, "outcome") shouldBe mapOf(
                    "identifier_set" to 2.0,
                    "tombstone" to 1.0,
                    "no_folkeregisterident" to 1.0,
                    "unresolved" to 1.0,
                    "invalid_identifier" to 1.0,
                )
                counts(PDL_AKTOR_IDENT_SET_TOTAL, "result") shouldBe mapOf("unknown" to 1.0, "stale" to 2.0, "unchanged" to 3.0, "applied" to 4.0)
                counts(PDL_AKTOR_PERSON_CHANGE_TOTAL, "change") shouldBe mapOf("merged" to 5.0, "split" to 6.0, "created" to 7.0, "deleted" to 8.0)
            }
        }

        test("a record outside partition 0 is rejected before the merge and counted nowhere") {
            val merge = FakePersonMerge()
            val set = identifierSet(faker.fnr()).toAktor()

            shouldThrow<PdlAktorPartitionsException> {
                handler(merge).handleBatch(listOf(aktorRecord(0L, set), aktorRecord(0L, set, partition = 1)))
            }

            assertSoftly {
                merge.batches shouldBe emptyList()
                counts(PDL_AKTOR_RECORD_TOTAL, "outcome") shouldBe emptyMap()
            }
        }

        test("a second partition at a later assignment stops the consumer for good before it handles or commits more") {
            val created = AtomicInteger()
            val merge = FakePersonMerge()
            val consumer = ExpandingTopicConsumer()
            val aktorConsumer = PdlAktorConsumer(
                consumerFactory = {
                    created.incrementAndGet()
                    consumer
                },
                handler = handler(merge),
            )

            withProductionLogs(ConsumerRunner::class.java, Level.WARN) { logs ->
                try {
                    aktorConsumer.listen()
                    // The runner logs whether it stops or restarts before it closes the consumer.
                    consumer.closedLatch.await(5, TimeUnit.SECONDS) shouldBe true
                } finally {
                    aktorConsumer.stop()
                }

                assertSoftly {
                    logs.logs.map { it.fields["event_type"] } shouldBe listOf("kafka_consumer_crashed")
                    created.get() shouldBe 1
                    merge.batches.map { batch -> batch.map { it.offset } } shouldBe listOf(listOf(0L))
                    consumer.committedOffsets.mapValues { it.value.offset() } shouldBe mapOf(TopicPartition(PDL_AKTOR_TOPIC, 0) to 1L)
                }
            }
        }

        test("a failed merge commits no offset and counts nothing; the retry commits after the merge and counts once") {
            val partition = TopicPartition(PDL_AKTOR_TOPIC, 0)
            val groupOffsets = ConcurrentHashMap<TopicPartition, OffsetAndMetadata>()
            val consumers = CopyOnWriteArrayList<RecordingConsumer>()
            val committed = CountDownLatch(1)
            val set = identifierSet(faker.fnr()).toAktor()
            val attempts = AtomicInteger()
            val merge = PersonMerge {
                if (attempts.incrementAndGet() == 1) error("database unavailable")
                PersonMergeResult(applied = 1)
            }
            val aktorConsumer = PdlAktorConsumer(
                consumerFactory = {
                    RecordingConsumer(groupOffsets, committed).also { consumer ->
                        consumer.deliver(aktorRecord(groupOffsets[partition]?.offset() ?: 0L, set))
                        consumers += consumer
                    }
                },
                handler = handler(merge),
            )

            try {
                aktorConsumer.listen()
                committed.await(5, TimeUnit.SECONDS) shouldBe true
            } finally {
                aktorConsumer.stop()
            }

            assertSoftly {
                attempts.get() shouldBe 2
                consumers.first().committedOffsets shouldBe emptyMap()
                groupOffsets[partition]?.offset() shouldBe 1L
                counts(PDL_AKTOR_RECORD_TOTAL, "outcome") shouldBe mapOf("identifier_set" to 1.0)
                counts(PDL_AKTOR_IDENT_SET_TOTAL, "result") shouldBe mapOf("applied" to 1.0)
            }
        }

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

/**
 * Handles one batch on a one-partition topic, then the topic gets a second partition and the group rebalances. [partitionsFor]
 * still answers from metadata cached before the expansion, as [org.apache.kafka.clients.consumer.KafkaConsumer] can. Like it,
 * this wraps an exception from the rebalance listener.
 */
private class ExpandingTopicConsumer : MockConsumer<String, Aktor?>("earliest") {
    val closedLatch = CountDownLatch(1)
    val committedOffsets: MutableMap<TopicPartition, OffsetAndMetadata> = ConcurrentHashMap()

    init {
        val partition = TopicPartition(PDL_AKTOR_TOPIC, 0)
        updatePartitions(PDL_AKTOR_TOPIC, partitionInfos(1))
        schedulePollTask {
            rebalance(listOf(partition))
            updateBeginningOffsets(mapOf(partition to 0L))
            addRecord(aktorRecord(0L, identifierSet(faker.fnr()).toAktor()))
        }
        schedulePollTask {
            updatePartitions(PDL_AKTOR_TOPIC, partitionInfos(2))
            rebalance(listOf(partition))
            addRecord(aktorRecord(1L, identifierSet(faker.fnr()).toAktor()))
        }
    }

    override fun partitionsFor(topic: String): List<PartitionInfo> = partitionInfos(1)

    override fun poll(timeout: Duration): ConsumerRecords<String, Aktor?> = try {
        super.poll(timeout)
    } catch (error: PdlAktorPartitionsException) {
        throw KafkaException("User rebalance callback throws an error", error)
    }

    override fun commitSync(offsets: Map<TopicPartition, OffsetAndMetadata>) {
        committedOffsets.putAll(offsets)
        super.commitSync(offsets)
    }

    override fun close() {
        super.close()
        closedLatch.countDown()
    }
}

private fun partitionInfos(count: Int) = (0 until count).map { PartitionInfo(PDL_AKTOR_TOPIC, it, null, emptyArray(), emptyArray()) }

private fun handler(merge: PersonMerge) = PdlAktorRecordHandler(MergePersonIdentifierSetsUseCase(merge, MicrometerPersonMergeMetrics()))

private class FakePersonMerge(private val result: PersonMergeResult = PersonMergeResult()) : PersonMerge {
    val batches = CopyOnWriteArrayList<List<PersonIdentifierSetEvent>>()

    override suspend fun apply(events: List<PersonIdentifierSetEvent>): PersonMergeResult {
        batches += events
        return result
    }
}

private fun identifierSet(current: String, vararg historical: String): PersonalIdentificationNumberSet {
    val resolution = PersonalIdentificationNumberSet.resolve(
        listOf(RegisteredIdentifier(current, historical = false)) + historical.map { RegisteredIdentifier(it, historical = true) },
    )
    return (resolution as PersonalIdentificationNumberSet.Resolution.Resolved).set
}

private fun PersonalIdentificationNumberSet.toAktor() = Aktor(
    listOf(folkeregisterident(current.value, current = true)) + historical.map { folkeregisterident(it.value, current = false) },
)

private fun folkeregisterident(fnr: String, current: Boolean) = identifikator(fnr, IdentType.FOLKEREGISTERIDENT, current)

private fun identifikator(idnummer: String, type: IdentType, current: Boolean) = Identifikator(idnummer, type, current)

private fun aktorRecord(offset: Long, aktor: Aktor?, partition: Int = 0) = ConsumerRecord(PDL_AKTOR_TOPIC, partition, offset, AKTOR_ID, aktor)

private fun clearPdlAktorMetrics() = listOf(PDL_AKTOR_RECORD_TOTAL, PDL_AKTOR_IDENT_SET_TOTAL, PDL_AKTOR_PERSON_CHANGE_TOTAL)
    .forEach { name -> METRICS_REGISTRY.find(name).meters().forEach(METRICS_REGISTRY::remove) }

private fun counts(name: String, tag: String): Map<String, Double> = METRICS_REGISTRY.find(name).counters().associate { it.id.getTag(tag).orEmpty() to it.count() }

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

    init {
        updatePartitions(PDL_AKTOR_TOPIC, listOf(PartitionInfo(PDL_AKTOR_TOPIC, 0, null, emptyArray(), emptyArray())))
    }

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

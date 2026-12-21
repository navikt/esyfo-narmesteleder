package no.nav.syfo.narmestelederrelasjon.infrastructure.kafka

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.narmestelederrelasjon.application.leesah.DeliverLeesah
import no.nav.syfo.narmestelederrelasjon.application.leesah.DeliveryResult
import no.nav.syfo.narmestelederrelasjon.infrastructure.ExposedLeesahDeliveryRepository
import no.nav.syfo.narmestelederrelasjon.infrastructure.LeesahOutbox
import no.nav.syfo.narmestelederrelasjon.infrastructure.kafka.NarmestelederLeesahProducer.Companion.NARMESTELEDER_LEESAH_TOPIC
import no.nav.syfo.platform.kafka.localKafkaSettings
import no.nav.syfo.platform.observability.ProductionLogs
import org.apache.kafka.clients.admin.Admin
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.testcontainers.kafka.KafkaContainer
import java.time.Duration
import java.time.OffsetDateTime
import java.util.UUID

class LeesahPublisherTest :
    FunSpec({
        val productionLogs = extension(ProductionLogs(KafkaLeesahPublisher::class.java))

        test("a producer paused after checking its claim cannot append a stale value after takeover and deletion") {
            TestDB.clearAllData()
            KafkaContainer("apache/kafka:4.0.0").use { broker ->
                broker.start()
                val settings = localKafkaSettings().copy(brokerUrl = broker.bootstrapServers)
                val config = mapOf("bootstrap.servers" to broker.bootstrapServers)
                Admin.create(config).use {
                    val topic = NewTopic(NARMESTELEDER_LEESAH_TOPIC, 3, 1.toShort()).configs(mapOf("cleanup.policy" to "compact"))
                    it.createTopics(listOf(topic)).all().get()
                }
                val db = TestDB.exposedDatabase
                val queue = ExposedLeesahDeliveryRepository(db)
                val key = UUID.randomUUID().toString()
                val partition = transaction(db) {
                    LeesahOutbox.append(key, "active")
                    LeesahOutbox.append(key, null)
                    LeesahOutbox.selectAll().first()[LeesahOutbox.partition]
                }
                KafkaProducer(config, StringSerializer(), StringSerializer()).use { direct ->
                    direct.send(ProducerRecord(NARMESTELEDER_LEESAH_TOPIC, key, "before")).get().partition() shouldBe partition
                }
                val publisher = KafkaLeesahPublisher(settings)
                val unacknowledged = requireNotNull(queue.claim(partition))
                publisher.publish(unacknowledged) { queue.owns(unacknowledged) } shouldBe DeliveryResult.SENT
                // The first pod dies after Kafka commit without marking SENT.
                expire(unacknowledged.id)
                val old = requireNotNull(queue.claim(partition))
                val stale = productionLogs.capture().use { logs ->
                    val outcome = publisher.publish(old) {
                        val wasOwner = queue.owns(old)
                        expire(old.id)
                        DeliverLeesah(queue, publisher) { _, _, _ -> }.execute(partition)
                        wasOwner
                    }
                    val event = logs.logs.single()
                    event.serialized.contains(key) shouldBe false
                    event.fields["event_type"] shouldBe "leesah_outbox_publish_failed"
                    outcome
                }
                assertSoftly {
                    stale shouldBe DeliveryResult.FENCED
                    queue.stats().pending shouldBe 0L
                    for (isolation in listOf("read_uncommitted", "read_committed")) {
                        KafkaConsumer(config + ("isolation.level" to isolation), StringDeserializer(), StringDeserializer()).use { reader ->
                            val target = TopicPartition(NARMESTELEDER_LEESAH_TOPIC, partition)
                            reader.assign(listOf(target))
                            reader.seekToBeginning(listOf(target))
                            val end = reader.endOffsets(listOf(target)).getValue(target)
                            val values = mutableListOf<Pair<String, String?>>()
                            val deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos()
                            while (reader.position(target) < end && System.nanoTime() < deadline) {
                                values += reader.poll(Duration.ofMillis(200)).map { it.key() to it.value() }
                            }
                            reader.position(target) shouldBe end
                            values shouldBe listOf(key to "before", key to "active", key to "active", key to null)
                        }
                    }
                }
            }
        }
    })

private fun expire(id: Long) = transaction(TestDB.exposedDatabase) {
    LeesahOutbox.update({ LeesahOutbox.id eq id }) {
        it[nextAttempt] = OffsetDateTime.now().minusMinutes(1)
    }
}

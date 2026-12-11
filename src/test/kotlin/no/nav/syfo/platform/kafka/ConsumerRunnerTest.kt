package no.nav.syfo.platform.kafka

import ch.qos.logback.classic.Level
import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.longs.shouldBeExactly
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import no.nav.syfo.platform.observability.Heartbeat
import no.nav.syfo.platform.observability.withProductionLogs
import no.nav.syfo.sykmelding.application.SENDT_SYKMELDING_TOPIC
import no.nav.syfo.sykmelding.infrastructure.kafka.SykmeldingsregisterKafkaConsumer
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.ConsumerRecords
import org.apache.kafka.clients.consumer.MockConsumer
import org.apache.kafka.clients.consumer.OffsetAndMetadata
import org.apache.kafka.common.KafkaException
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.config.ConfigException
import org.apache.kafka.common.errors.AuthenticationException
import org.apache.kafka.common.errors.AuthorizationException
import org.apache.kafka.common.errors.RecordDeserializationException
import org.apache.kafka.common.errors.SaslAuthenticationException
import org.apache.kafka.common.errors.TopicAuthorizationException
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.record.TimestampType
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ConsumerRunnerTest :
    FunSpec({
        test("commits the highest next offset per partition after handling a batch") {
            val topicPartitions = listOf(TopicPartition(TOPIC, 0), TopicPartition(TOPIC, 1))
            val consumer = RecordingMockConsumer()
            val handled = CountDownLatch(1)
            var handledOffsets = emptyList<Long>()
            val runner = runner(
                consumerFactory = { consumer },
                handler = { records ->
                    handledOffsets = records.map { it.offset() }
                    handled.countDown()
                },
            )
            consumer.scheduleBatch(
                ConsumerRecord(TOPIC, 0, 2L, "key", "value"),
                ConsumerRecord(TOPIC, 0, 4L, "key", "value"),
                ConsumerRecord(TOPIC, 1, 7L, "key", "value"),
            )

            runner.start()
            handled.awaitOrFail()
            runner.close()

            assertSoftly {
                handledOffsets.shouldContainExactly(2L, 4L, 7L)
                consumer.committedOffsets.mapValues { it.value.offset() } shouldBe mapOf(
                    topicPartitions[0] to 5L,
                    topicPartitions[1] to 8L,
                )
                consumer.commitCount shouldBeExactly 1L
                consumer.closeCount shouldBeExactly 1L
            }
        }

        test("does not commit a failed batch and redelivers it after restarting") {
            val partition = TopicPartition(TOPIC, 0)
            val consumers = mutableListOf<RecordingMockConsumer>()
            val attempts = AtomicInteger()
            val handledTwice = CountDownLatch(2)
            val runner = runner(
                consumerFactory = {
                    RecordingMockConsumer().also { consumer ->
                        consumers += consumer
                        consumer.scheduleBatch(ConsumerRecord(TOPIC, 0, 0L, "key", "value"))
                    }
                },
                handler = {
                    handledTwice.countDown()
                    if (attempts.getAndIncrement() == 0) error("temporary handler failure")
                },
                initialBackoff = 1.milliseconds,
                maxBackoff = 1.milliseconds,
            )

            runner.start()
            handledTwice.awaitOrFail()
            runner.close()

            assertSoftly {
                consumers.size shouldBe 2
                consumers[0].committedOffsets shouldBe emptyMap()
                consumers[1].committedOffsets[partition]?.offset() shouldBe 1L
            }
        }

        test("restarts after a temporary poll failure") {
            val partition = TopicPartition(TOPIC, 0)
            val consumers = mutableListOf<RecordingMockConsumer>()
            val handled = CountDownLatch(1)
            val runner = runner(
                consumerFactory = {
                    if (consumers.isEmpty()) {
                        FailingPollConsumer().also(consumers::add)
                    } else {
                        RecordingMockConsumer().also { consumer ->
                            consumers += consumer
                            consumer.scheduleBatch(ConsumerRecord(TOPIC, 0, 0L, "key", "value"))
                        }
                    }
                },
                handler = { handled.countDown() },
                initialBackoff = 1.milliseconds,
                maxBackoff = 1.milliseconds,
            )

            runner.start()
            handled.awaitOrFail()
            runner.close()

            assertSoftly {
                consumers.size shouldBe 2
                consumers.all { it.closed() } shouldBe true
            }
        }

        test("join times out while running and close joins the stopped loop") {
            val consumer = RecordingMockConsumer()
            val runner = runner(consumerFactory = { consumer }, handler = {})
            runner.start()
            try {
                runner.join(10.milliseconds) shouldBe false
            } finally {
                runner.close()
            }
            assertSoftly {
                runner.join(1.seconds) shouldBe true
                consumer.closed() shouldBe true
            }
        }

        test("factory failures double backoff to the cap and a healthy lifecycle resets it") {
            val attempts = AtomicInteger()
            val polling = CountDownLatch(1)
            val consumer = RecordingMockConsumer()
            consumer.schedulePollTask { polling.countDown() }
            val runner = ConsumerRunner(
                consumerFactory = {
                    when (attempts.getAndIncrement()) {
                        0, 1, 2, 3 -> error("temporary factory failure")
                        4 -> {
                            Thread.sleep(1_100)
                            error("failure after a healthy lifecycle")
                        }
                        else -> consumer
                    }
                },
                topics = listOf(TOPIC),
                handler = {},
                initialBackoff = 1.milliseconds,
                maxBackoff = 4.milliseconds,
                healthyResetThreshold = 1.seconds,
            )
            withProductionLogs(ConsumerRunner::class.java, Level.WARN) { logs ->
                runner.start()
                try {
                    polling.awaitOrFail()
                } finally {
                    runner.close()
                }
                logs.logs.filter { it.fields["event_type"] == "kafka_consumer_restarted" }
                    .map { (it.fields["backoff_millis"] as Number).toLong() }
                    .shouldContainExactly(1L, 2L, 4L, 4L, 1L)
            }
        }

        test("wrapped configuration failure from the factory stops without retry") {
            val attempts = AtomicInteger()
            val failure = KafkaException("wrapper-canary", ConfigException("configuration-canary"))
            var reported: Throwable? = null
            val runner = ConsumerRunner<String, String?>(
                consumerFactory = {
                    attempts.incrementAndGet()
                    throw failure
                },
                topics = listOf(TOPIC),
                handler = {},
            )
            runner.start { reported = it }
            try {
                runner.join(5.seconds) shouldBe true
                assertSoftly {
                    attempts.get() shouldBe 1
                    reported shouldBe failure
                }
            } finally {
                runner.close()
            }
        }

        test("empty polls refresh the internal heartbeat") {
            val clock = MutableClock(Instant.parse("2026-01-01T00:00:00Z"))
            val heartbeat = Heartbeat(clock, 10.milliseconds)
            val consumer = RecordingMockConsumer()
            val polled = CountDownLatch(1)
            consumer.schedulePollTask { clock.current += 20.milliseconds }
            consumer.schedulePollTask { polled.countDown() }
            val runner = ConsumerRunner(
                consumerFactory = { consumer },
                topics = listOf(TOPIC),
                handler = {},
                heartbeat = heartbeat,
            )
            runner.start()
            try {
                polled.awaitOrFail()
                runner.isAlive() shouldBe true
            } finally {
                runner.close()
            }
            clock.current += 20.milliseconds
            runner.isAlive() shouldBe false
        }

        test("stops and logs fatal authentication, authorization, and configuration failures") {
            listOf(
                AuthenticationException("auth-canary"),
                AuthorizationException("authorization-canary"),
                SaslAuthenticationException("sasl-canary"),
                TopicAuthorizationException("topic-authorization-canary", setOf(TOPIC)),
                KafkaException("wrapper-canary", ConfigException("configuration-canary")),
            ).forEach { failure ->
                val fatalReported = CountDownLatch(1)
                val consumer = ThrowingPollConsumer(failure)
                val runner = runner(
                    consumerFactory = { consumer },
                    handler = {},
                    initialBackoff = 1.milliseconds,
                    maxBackoff = 1.milliseconds,
                )

                withProductionLogs(ConsumerRunner::class.java, Level.WARN) { logs ->
                    try {
                        runner.start { fatalReported.countDown() }
                        fatalReported.awaitOrFail()
                        runner.join(5.seconds) shouldBe true
                    } finally {
                        runner.close()
                    }

                    assertSoftly {
                        consumer.closed() shouldBe true
                        logs.logs.none { it.fields["event_type"] == "kafka_consumer_restarted" } shouldBe true
                        logs.logs.single { it.fields["event_type"] == "kafka_consumer_crashed" }.fields.let { fields ->
                            fields["level"] shouldBe "ERROR"
                            fields["consumer"] shouldBe CONSUMER_NAME
                            fields["upstream"] shouldBe "kafka"
                            (fields["lifecycle_millis"] as Number).toLong() shouldBeGreaterThanOrEqual 0L
                        }
                        logs.logs.none { log ->
                            listOf(
                                "auth-canary",
                                "authorization-canary",
                                "sasl-canary",
                                "topic-authorization-canary",
                                "configuration-canary",
                            ).any(log.serialized::contains)
                        } shouldBe true
                    }
                }
            }
        }

        test("retries a Schema Registry 401 or 403 while reading a record") {
            listOf(
                AuthenticationException("schema-registry-canary"),
                AuthorizationException("schema-registry-canary"),
            ).forEach { failure ->
                val handled = CountDownLatch(1)
                val created = AtomicInteger()
                val runner = runner(
                    consumerFactory = {
                        if (created.getAndIncrement() == 0) {
                            ThrowingPollConsumer(undecodableRecord(failure))
                        } else {
                            RecordingMockConsumer().also { it.scheduleBatch(ConsumerRecord(TOPIC, 0, 0L, "key", "value")) }
                        }
                    },
                    handler = { handled.countDown() },
                    initialBackoff = 1.milliseconds,
                    maxBackoff = 1.milliseconds,
                )

                withProductionLogs(ConsumerRunner::class.java, Level.WARN) { logs ->
                    try {
                        runner.start()
                        handled.awaitOrFail()
                    } finally {
                        runner.close()
                    }

                    assertSoftly {
                        logs.logs.single { it.fields["event_type"] == "kafka_consumer_restarted" }.fields.let { fields ->
                            fields["level"] shouldBe "WARN"
                            (fields["backoff_millis"] as Number).toLong() shouldBeExactly 1L
                        }
                        logs.logs.none { it.fields["event_type"] == "kafka_consumer_crashed" } shouldBe true
                        logs.logs.none { it.serialized.contains("schema-registry-canary") } shouldBe true
                    }
                }
            }
        }

        test("stops cleanly and closes the active consumer once") {
            val polling = CountDownLatch(1)
            val consumer = RecordingMockConsumer()
            val runner = runner(
                consumerFactory = { consumer.also { it.schedulePollTask { polling.countDown() } } },
                handler = {},
            )

            runner.start()
            polling.awaitOrFail()
            runner.close()

            assertSoftly {
                consumer.closed() shouldBe true
                consumer.closeCount shouldBeExactly 1L
            }
        }

        test("logs a failing close and restarts with the next consumer") {
            val handled = CountDownLatch(1)
            val created = AtomicInteger()
            val runner = runner(
                consumerFactory = {
                    val consumer = if (created.getAndIncrement() == 0) FailingCloseConsumer() else RecordingMockConsumer()
                    consumer.also { it.scheduleBatch(ConsumerRecord(TOPIC, 0, 0L, "key", "value")) }
                },
                handler = {
                    if (created.get() == 1) error("temporary handler failure")
                    handled.countDown()
                },
                initialBackoff = 1.milliseconds,
                maxBackoff = 1.milliseconds,
            )

            withProductionLogs(ConsumerRunner::class.java, Level.WARN) { logs ->
                try {
                    runner.start()
                    handled.awaitOrFail()
                } finally {
                    runner.close()
                }

                assertSoftly {
                    logs.logs.count { it.fields["event_type"] == "kafka_consumer_restarted" } shouldBe 1
                    logs.logs.single { it.fields["event_type"] == "kafka_consumer_close_failed" }.fields.let { fields ->
                        fields["level"] shouldBe "ERROR"
                        fields["consumer"] shouldBe CONSUMER_NAME
                        fields["upstream"] shouldBe "kafka"
                        fields["operation"] shouldBe "kafka_consumer.close"
                        fields["error_code"] shouldBe "CONSUMER_CLOSE_FAILURE"
                        fields["exception_type"] shouldBe "KafkaException"
                    }
                    logs.logs.none { log ->
                        listOf(CLOSE_OUTER_CANARY, CLOSE_CAUSE_CANARY).any(log.serialized::contains)
                    } shouldBe true
                }
            }
        }

        test("a failing close after stop ends the loop") {
            val polling = CountDownLatch(1)
            val created = AtomicInteger()
            val runner = runner(
                consumerFactory = {
                    created.incrementAndGet()
                    FailingCloseConsumer().also { it.schedulePollTask { polling.countDown() } }
                },
                handler = {},
            )

            withProductionLogs(ConsumerRunner::class.java, Level.WARN) { logs ->
                try {
                    runner.start()
                    polling.awaitOrFail()
                    runner.stop()

                    assertSoftly {
                        runner.join(5.seconds) shouldBe true
                        created.get() shouldBe 1
                        logs.logs.count { it.fields["event_type"] == "kafka_consumer_close_failed" } shouldBe 1
                    }
                } finally {
                    runner.close()
                }
            }
        }

        test("does not log message payloads included in handler exceptions") {
            val payload = "payload-canary"
            val handled = CountDownLatch(1)
            val attempts = AtomicInteger()
            val runner = runner(
                consumerFactory = {
                    RecordingMockConsumer().also { consumer ->
                        consumer.scheduleBatch(ConsumerRecord(TOPIC, 0, 0L, "key", payload))
                    }
                },
                handler = {
                    if (attempts.getAndIncrement() == 0) throw IllegalStateException(payload)
                    handled.countDown()
                },
                initialBackoff = 1.milliseconds,
                maxBackoff = 1.milliseconds,
            )

            withProductionLogs(ConsumerRunner::class.java, Level.WARN) { logs ->
                runner.start()
                handled.awaitOrFail()
                runner.close()

                assertSoftly {
                    logs.logs.single { it.fields["event_type"] == "kafka_consumer_restarted" }.fields.let { fields ->
                        fields["level"] shouldBe "WARN"
                        fields["consumer"] shouldBe CONSUMER_NAME
                        fields["upstream"] shouldBe "kafka"
                    }
                    logs.logs.none { it.serialized.contains(payload) } shouldBe true
                }
            }
        }

        test("the sykmeldingsregister consumer uses earliest offsets and processes without logging the payload") {
            val partition = TopicPartition(SENDT_SYKMELDING_TOPIC, 0)
            val payload = "payload-canary"
            val committed = CountDownLatch(1)
            val consumer = RecordingMockConsumer(committed)
            val handled = mutableListOf<String?>()
            val sykmeldingsregisterConsumer = SykmeldingsregisterKafkaConsumer(
                consumerFactory = { consumer },
                handler = { records -> handled += records.map { it.value() } },
            )
            consumer.scheduleBatch(ConsumerRecord(SENDT_SYKMELDING_TOPIC, 0, 0L, "key", payload))

            val properties = SykmeldingsregisterKafkaConsumer.kafkaConsumerProperties(localKafkaSettings())
            assertSoftly {
                properties.getProperty("group.id") shouldBe "esyfo-narmesteleder-sykmeldingsregister-consumer"
                properties.getProperty("auto.offset.reset") shouldBe "earliest"
                properties.getProperty("enable.auto.commit") shouldBe "false"
            }

            withProductionLogs(ConsumerRunner::class.java, Level.INFO) { logs ->
                sykmeldingsregisterConsumer.listen()
                committed.awaitOrFail()
                sykmeldingsregisterConsumer.stop()

                logs.logs.none { it.serialized.contains(payload) } shouldBe true
            }

            assertSoftly {
                handled shouldBe listOf(payload)
                consumer.committedOffsets[partition]?.offset() shouldBe 1L
            }
        }
    })

private const val TOPIC = "test-topic"
private const val CONSUMER_NAME = "sykmeldingsregister"
private const val CLOSE_OUTER_CANARY = "close-outer-canary"
private const val CLOSE_CAUSE_CANARY = "close-cause-canary"

private class MutableClock(var current: Instant) : Clock {
    override fun now(): Instant = current
}

private fun RecordingMockConsumer.scheduleBatch(vararg records: ConsumerRecord<String, String?>) {
    val partitions = records.map { TopicPartition(it.topic(), it.partition()) }.distinct()
    schedulePollTask {
        rebalance(partitions)
        updateBeginningOffsets(partitions.associateWith { 0L })
        records.forEach(::addRecord)
    }
}

private fun runner(
    consumerFactory: () -> RecordingMockConsumer,
    handler: BatchMessageHandler<String, String?>,
    initialBackoff: kotlin.time.Duration = 10.milliseconds,
    maxBackoff: kotlin.time.Duration = 100.milliseconds,
) = ConsumerRunner(
    consumerFactory = consumerFactory,
    topics = listOf(TOPIC),
    handler = handler,
    coroutineName = CONSUMER_NAME,
    initialBackoff = initialBackoff,
    maxBackoff = maxBackoff,
)

private fun CountDownLatch.awaitOrFail() {
    await(5, TimeUnit.SECONDS) shouldBe true
}

private open class RecordingMockConsumer(
    private val committed: CountDownLatch? = null,
) : MockConsumer<String, String?>("earliest") {
    val committedOffsets = mutableMapOf<TopicPartition, OffsetAndMetadata>()
    var commitCount = 0L
        private set
    var closeCount = 0L
        private set

    override fun commitSync(offsets: Map<TopicPartition, OffsetAndMetadata>) {
        commitCount++
        committedOffsets.putAll(offsets)
        super.commitSync(offsets)
        committed?.countDown()
    }

    override fun close() {
        closeCount++
        super.close()
    }
}

private class FailingPollConsumer : RecordingMockConsumer() {
    private val failed = AtomicInteger()

    override fun poll(timeout: Duration?): ConsumerRecords<String, String?> {
        if (failed.getAndIncrement() == 0) error("temporary poll failure")
        return super.poll(timeout)
    }
}

private class ThrowingPollConsumer(
    private val failure: Throwable,
) : RecordingMockConsumer() {
    override fun poll(timeout: Duration?): ConsumerRecords<String, String?> = throw failure
}

private class FailingCloseConsumer : RecordingMockConsumer() {
    override fun close() {
        super.close()
        throw KafkaException(CLOSE_OUTER_CANARY, IllegalStateException(CLOSE_CAUSE_CANARY))
    }
}

// Kafka wraps whatever the deserializer throws, such as a Schema Registry 401 or 403, like this.
private fun undecodableRecord(cause: Throwable) = RecordDeserializationException(
    RecordDeserializationException.DeserializationExceptionOrigin.VALUE,
    TopicPartition(TOPIC, 0),
    0L,
    0L,
    TimestampType.NO_TIMESTAMP_TYPE,
    null,
    null,
    RecordHeaders(),
    "Error deserializing VALUE for partition $TOPIC-0 at offset 0",
    cause,
)

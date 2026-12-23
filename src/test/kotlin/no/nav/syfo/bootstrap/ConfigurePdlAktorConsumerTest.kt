package no.nav.syfo.bootstrap

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.server.application.ServerReady
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import no.nav.person.pdl.aktor.v2.Aktor
import no.nav.syfo.person.infrastructure.kafka.PdlAktorConsumerSettings
import no.nav.syfo.platform.kafka.BatchMessageHandler
import no.nav.syfo.platform.kafka.localKafkaSettings
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener
import org.apache.kafka.clients.consumer.MockConsumer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

class ConfigurePdlAktorConsumerTest :
    FunSpec({
        test("a disabled pdl.aktor-v2 consumer is never created") {
            val created = AtomicBoolean(false)
            testApplication {
                application {
                    configurePdlAktorConsumer(localKafkaSettings(), settings(enabled = false), handler = { error("not created") }) {
                        created.set(true)
                        MockConsumer("earliest")
                    }
                    monitor.raise(ServerReady, environment)
                }
                startApplication()
            }

            created.get() shouldBe false
        }

        test("an enabled consumer subscribes to pdl.aktor-v2 when the server is ready and closes when the application stops") {
            val subscribed = CompletableDeferred<Collection<String>>()
            val consumer = object : MockConsumer<String, Aktor?>("earliest") {
                override fun subscribe(topics: Collection<String>, listener: ConsumerRebalanceListener) {
                    super.subscribe(topics, listener)
                    subscribed.complete(topics)
                }
            }
            testApplication {
                application {
                    configurePdlAktorConsumer(localKafkaSettings(), settings(enabled = true), handler = { BatchMessageHandler { } }) { consumer }
                    monitor.raise(ServerReady, environment)
                }
                startApplication()

                withTimeout(5.seconds) { subscribed.await() } shouldBe listOf("pdl.aktor-v2")
            }

            consumer.closed() shouldBe true
        }
    })

private fun settings(enabled: Boolean) = PdlAktorConsumerSettings(enabled = enabled, groupId = "group", autoOffsetReset = "earliest")

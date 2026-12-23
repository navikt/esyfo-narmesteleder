package no.nav.syfo.bootstrap

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.server.application.ServerReady
import io.ktor.server.application.install
import io.ktor.server.testing.testApplication
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import no.nav.syfo.TestDB
import no.nav.syfo.narmestelederrelasjon.application.leesah.DeliveryResult
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahDeliveryMetrics
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahPublisher
import no.nav.syfo.narmestelederrelasjon.infrastructure.DeliveryState
import no.nav.syfo.narmestelederrelasjon.infrastructure.LeesahOutbox
import no.nav.syfo.narmestelederrelasjon.infrastructure.MicrometerLeesahDeliveryMetrics
import no.nav.syfo.narmestelederrelasjon.narmestelederrelasjonDependencies
import no.nav.syfo.platform.kafka.localKafkaSettings
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin
import kotlin.time.Duration.Companion.seconds

class ConfigureLeesahOutboxTest :
    FunSpec({
        test("the default mirror does not start outbox publishers or require their dependencies") {
            testApplication {
                application {
                    configureLeesahOutbox(localKafkaSettings())
                    monitor.raise(ServerReady, environment)
                }
                startApplication()
            }
        }

        test("a pod publishes without promotion and exposes delivery and queue metrics") {
            TestDB.clearAllData()
            val db = TestDB.exposedDatabase
            transaction(db) { LeesahOutbox.append("A", null) }
            val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
            val overrides = module {
                single { db }
                single<LeesahPublisher> { LeesahPublisher { _, owns -> if (owns()) DeliveryResult.SENT else null } }
                single { MicrometerLeesahDeliveryMetrics(registry) } bind LeesahDeliveryMetrics::class
            }
            testApplication {
                application {
                    install(Koin) { modules(narmestelederrelasjonDependencies(), overrides) }
                    configureLeesahOutbox(localKafkaSettings().copy(leesahOutboxEnabled = true))
                    monitor.raise(ServerReady, environment)
                }
                startApplication()
                eventually(5.seconds) {
                    transaction(db) { LeesahOutbox.selectAll().single()[LeesahOutbox.state] } shouldBe DeliveryState.SENT
                    val metrics = registry.scrape()
                    metrics shouldContain "syfo_narmesteleder_leesah_outbox_attempts_total{outcome=\"sent\"} 1"
                    metrics shouldContain "syfo_narmesteleder_leesah_outbox_observed_timestamp_seconds"
                    metrics shouldContain "syfo_narmesteleder_leesah_outbox_failed 0"
                }
            }
        }
    })

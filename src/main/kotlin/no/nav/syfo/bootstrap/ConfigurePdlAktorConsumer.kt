package no.nav.syfo.bootstrap

import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopPreparing
import io.ktor.server.application.ServerReady
import kotlinx.coroutines.runBlocking
import no.nav.person.pdl.aktor.v2.Aktor
import no.nav.syfo.person.infrastructure.kafka.PdlAktorConsumer
import no.nav.syfo.person.infrastructure.kafka.PdlAktorConsumerSettings
import no.nav.syfo.person.infrastructure.kafka.PdlAktorRecordHandler
import no.nav.syfo.platform.kafka.BatchMessageHandler
import no.nav.syfo.platform.kafka.KafkaSettings
import org.apache.kafka.clients.consumer.Consumer
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.koin.ktor.ext.get

/** Starts the `pdl.aktor-v2` consumer on every pod, but only when [settings] enable it. */
internal fun Application.configurePdlAktorConsumer(
    kafka: KafkaSettings,
    settings: PdlAktorConsumerSettings,
    handler: () -> BatchMessageHandler<String, Aktor?> = { PdlAktorRecordHandler(get()) },
    consumerFactory: () -> Consumer<String, Aktor?> = { KafkaConsumer(PdlAktorConsumer.kafkaConsumerProperties(kafka, settings)) },
) {
    if (!settings.enabled) return

    val consumer = PdlAktorConsumer(consumerFactory, handler())
    monitor.subscribe(ServerReady) { consumer.listen() }
    monitor.subscribe(ApplicationStopPreparing) { runBlocking { consumer.stop() } }
}

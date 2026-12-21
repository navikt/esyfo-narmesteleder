package no.nav.syfo.bootstrap

import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopPreparing
import io.ktor.server.application.ServerReady
import kotlinx.coroutines.runBlocking
import no.nav.syfo.narmestelederrelasjon.application.leesah.DeliverLeesah
import no.nav.syfo.narmestelederrelasjon.infrastructure.ExposedLeesahDeliveryRepository
import no.nav.syfo.narmestelederrelasjon.infrastructure.LeesahOutbox
import no.nav.syfo.narmestelederrelasjon.infrastructure.MicrometerLeesahDeliveryMetrics
import no.nav.syfo.platform.kafka.KafkaSettings
import no.nav.syfo.platform.scheduling.BackgroundLoop
import org.koin.ktor.ext.get
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal fun Application.configureLeesahOutbox(settings: KafkaSettings) {
    if (!settings.leesahOutboxEnabled) return
    val queue = get<ExposedLeesahDeliveryRepository>()
    val metrics = get<MicrometerLeesahDeliveryMetrics>()
    val worker = get<DeliverLeesah>()
    val loops = List(LeesahOutbox.PARTITIONS) { partition ->
        BackgroundLoop("leesah-outbox-$partition", 1.seconds) { worker.execute(partition) }
    } + listOf(
        BackgroundLoop("leesah-outbox-stats", 15.seconds) { metrics.refresh(queue.stats()) },
        BackgroundLoop("leesah-outbox-cleanup", 1.minutes) { queue.cleanup() },
    )
    monitor.subscribe(ServerReady) { loops.forEach { it.start(this) } }
    monitor.subscribe(ApplicationStopPreparing) { runBlocking { loops.forEach { it.stop() } } }
}

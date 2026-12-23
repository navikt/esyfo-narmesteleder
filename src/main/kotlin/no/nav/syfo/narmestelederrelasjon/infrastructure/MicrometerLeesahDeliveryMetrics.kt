package no.nav.syfo.narmestelederrelasjon.infrastructure

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import no.nav.syfo.narmestelederrelasjon.application.leesah.DeliveryResult
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahDeliveryMetrics
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahQueueStats
import no.nav.syfo.platform.observability.METRICS_NS
import no.nav.syfo.platform.observability.METRICS_REGISTRY
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

internal class MicrometerLeesahDeliveryMetrics(private val registry: MeterRegistry = METRICS_REGISTRY) : LeesahDeliveryMetrics {
    private val prefix = "${METRICS_NS}_leesah_outbox"
    private val pending = gauge("pending")
    private val failed = gauge("failed")
    private val oldest = gauge("oldest_timestamp_seconds")
    private val observed = gauge("observed_timestamp_seconds")
    private val reclaimed = registry.counter("${prefix}_reclaimed_total")
    private val latency = registry.timer("${prefix}_delivery_duration")

    override fun record(result: DeliveryResult?, reclaimed: Boolean, elapsedNanos: Long) {
        if (reclaimed) this.reclaimed.increment()
        registry.counter("${prefix}_attempts_total", "outcome", result?.name?.lowercase() ?: "claim_lost").increment()
        latency.record(elapsedNanos, TimeUnit.NANOSECONDS)
    }

    fun refresh(stats: LeesahQueueStats) {
        pending.set(stats.pending)
        failed.set(stats.failed)
        oldest.set(stats.oldest?.epochSecond ?: 0L)
        observed.set(Instant.now().epochSecond)
    }

    private fun gauge(name: String) = AtomicLong().also { value ->
        Gauge.builder("${prefix}_$name", value) { it.get().toDouble() }.register(registry)
    }
}

package no.nav.syfo.narmestelederrelasjon.application.leesah

import java.time.Instant
import java.util.UUID

internal class LeesahDelivery(
    val id: Long,
    val key: String,
    val payload: ByteArray?,
    val partition: Int,
    val token: UUID,
    val attempt: Int,
    val reclaimed: Boolean,
)

internal enum class DeliveryResult { SENT, UNKNOWN, FENCED }

internal data class LeesahQueueStats(val pending: Long, val failed: Long, val oldest: Instant?)

internal interface LeesahDeliveryQueue {
    suspend fun claim(partition: Int): LeesahDelivery?
    suspend fun owns(delivery: LeesahDelivery): Boolean
    suspend fun finish(delivery: LeesahDelivery, result: DeliveryResult): Boolean
}

internal fun interface LeesahPublisher {
    /** Fence the previous producer before checking ownership. Null means the lease was lost. */
    suspend fun publish(delivery: LeesahDelivery, stillOwned: suspend () -> Boolean): DeliveryResult?
}

internal fun interface LeesahDeliveryMetrics {
    fun record(result: DeliveryResult?, reclaimed: Boolean, elapsedNanos: Long)
}

internal class DeliverLeesah(
    private val queue: LeesahDeliveryQueue,
    private val publisher: LeesahPublisher,
    private val metrics: LeesahDeliveryMetrics,
) {
    suspend fun execute(partition: Int) {
        repeat(25) {
            val delivery = queue.claim(partition) ?: return
            val started = System.nanoTime()
            val result = publisher.publish(delivery) { queue.owns(delivery) }
            val acknowledged = result != null && queue.finish(delivery, result)
            metrics.record(result.takeIf { acknowledged }, delivery.reclaimed, System.nanoTime() - started)
            if (!acknowledged || result != DeliveryResult.SENT) return
        }
    }
}

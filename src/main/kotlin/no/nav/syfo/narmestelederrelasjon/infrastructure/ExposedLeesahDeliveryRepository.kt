package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.narmestelederrelasjon.application.leesah.DeliveryResult
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahDelivery
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahDeliveryQueue
import no.nav.syfo.narmestelederrelasjon.application.leesah.LeesahQueueStats
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.core.CustomFunction
import org.jetbrains.exposed.v1.core.LiteralOp
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.alias
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.min
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.notExists
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import java.sql.Connection.TRANSACTION_READ_COMMITTED
import java.time.OffsetDateTime
import java.time.ZoneOffset.UTC
import java.util.UUID
import kotlin.random.Random

internal class ExposedLeesahDeliveryRepository(private val database: Database) : LeesahDeliveryQueue {
    private val table = LeesahOutbox
    private val now = CustomFunction("clock_timestamp", table.nextAttempt.columnType)
    private val skipLocked = ForUpdateOption.PostgreSQL.ForUpdate(ForUpdateOption.PostgreSQL.MODE.SKIP_LOCKED)
    private val sent = LiteralOp(table.state.columnType, DeliveryState.SENT)
    private val claimed = LiteralOp(table.state.columnType, DeliveryState.CLAIMED)
    private val ready = LiteralOp(table.state.columnType, DeliveryState.READY)

    override suspend fun claim(partition: Int): LeesahDelivery? = database.ioTransaction(TRANSACTION_READ_COMMITTED) {
        val active = table.select(table.id).where { (table.partition eq partition) and (table.state eq claimed) }
        val expired = table.select(table.columns + now).where {
            (table.partition eq partition) and (table.state eq claimed) and (table.nextAttempt lessEq CurrentTimestampWithTimeZone)
        }.forUpdate(skipLocked).singleOrNull()
        // Select a single candidate before SKIP LOCKED: a competing pod must not skip to the next key on this partition.
        val row = expired ?: table.select(table.columns + now).where {
            (table.id inSubQuery firstDue(partition)) and (table.state eq ready) and notExists(active)
        }.forUpdate(skipLocked).singleOrNull() ?: return@ioTransaction null
        if (row[table.attempt] == MAX_ATTEMPTS) {
            table.update({ table.id eq row[table.id] }) {
                it[state] = DeliveryState.FAILED
                it[token] = null
                it[lastFailure] = DeliveryResult.UNKNOWN.name
            }
            return@ioTransaction null
        }
        val delivery = LeesahDelivery(
            row[table.id],
            row[table.key],
            row[table.payload],
            partition,
            UUID.randomUUID(),
            row[table.attempt] + 1,
            expired != null,
        )
        table.update({ table.id eq delivery.id }) {
            it[state] = DeliveryState.CLAIMED
            it[token] = delivery.token
            it[attempt] = delivery.attempt
            it[nextAttempt] = row[now].plusMinutes(2)
        }
        delivery
    }

    override suspend fun owns(delivery: LeesahDelivery): Boolean = database.ioTransaction(TRANSACTION_READ_COMMITTED) {
        val row = table.select(table.nextAttempt, now).where { ownsClaim(delivery) }.singleOrNull()
        // Leave time for send, commit and the database acknowledgement after producer initialization.
        row != null && row[table.nextAttempt].isAfter(row[now].plusSeconds(60))
    }

    override suspend fun finish(delivery: LeesahDelivery, result: DeliveryResult): Boolean = database.ioTransaction(TRANSACTION_READ_COMMITTED) {
        val at = table.select(now).where { ownsClaim(delivery) }.forUpdate().singleOrNull()?.get(now) ?: return@ioTransaction false
        table.update({ ownsClaim(delivery) }) {
            it[token] = null
            if (result == DeliveryResult.SENT) {
                it[state] = DeliveryState.SENT
                it[sentAt] = at
                it[lastFailure] = null
            } else {
                it[state] = if (delivery.attempt == MAX_ATTEMPTS) DeliveryState.FAILED else DeliveryState.READY
                it[lastFailure] = result.name
                val delay = minOf(300L, 2L shl delivery.attempt)
                it[nextAttempt] = at.plusSeconds(Random.nextLong(delay / 2, delay + 1))
            }
        } == 1
    }

    suspend fun cleanup(): Int = database.ioTransaction(TRANSACTION_READ_COMMITTED) {
        val cutoff = OffsetDateTime.now(UTC).minusDays(180)
        val ids = table.select(table.id).where { (table.state eq sent) and (table.sentAt lessEq cutoff) }
            .orderBy(table.sentAt to SortOrder.ASC, table.id to SortOrder.ASC)
            .limit(1000).forUpdate(skipLocked).map { it[table.id] }
        if (ids.isEmpty()) 0 else table.deleteWhere { table.id inList ids }
    }

    suspend fun stats(): LeesahQueueStats = database.ioTransaction(TRANSACTION_READ_COMMITTED) {
        val count = table.id.count()
        val oldest = table.createdAt.min()
        val rows = table.select(table.state, count, oldest).where { table.state neq sent }.groupBy(table.state).toList()
        LeesahQueueStats(
            pending = rows.filter { it[table.state] != DeliveryState.FAILED }.sumOf { it[count] },
            failed = rows.singleOrNull { it[table.state] == DeliveryState.FAILED }?.get(count) ?: 0L,
            oldest = rows.mapNotNull { it[oldest] }.minOrNull()?.toInstant(),
        )
    }

    private fun firstDue(partition: Int) = with(table) {
        val earlier = table.alias("earlier")
        val predecessor = earlier.select(earlier[id]).where {
            (earlier[key] eq key) and (earlier[id] less id) and (earlier[state] neq sent)
        }
        select(id).where {
            (table.partition eq partition) and (state eq ready) and
                (nextAttempt lessEq CurrentTimestampWithTimeZone) and notExists(predecessor)
        }.orderBy(nextAttempt to SortOrder.ASC, id to SortOrder.ASC).limit(1)
    }

    private fun ownsClaim(delivery: LeesahDelivery) = with(table) {
        (id eq delivery.id) and (state eq claimed) and (token eq delivery.token) and (nextAttempt greater now)
    }

    private companion object {
        const val MAX_ATTEMPTS = 10
    }
}

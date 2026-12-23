package no.nav.syfo.narmestelederrelasjon.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import no.nav.syfo.TestDB
import no.nav.syfo.narmestelederrelasjon.application.leesah.DeliveryResult
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.time.OffsetDateTime
import java.time.ZoneOffset.UTC

class LeesahDeliveryTest :
    FunSpec({
        val db = TestDB.exposedDatabase
        val queue = ExposedLeesahDeliveryRepository(db)
        val table = LeesahOutbox
        beforeTest { TestDB.clearAllData() }

        test("only one pod claims a partition, an expired send repeats before its tombstone, and a stale ack loses") {
            val partition = transaction(db) {
                table.append("A", "active")
                table.append("A", null)
                table.append("B", "other")
                val target = table.selectAll().orderBy(table.id).first()[table.partition]
                table.update { it[partition] = target }
                target
            }
            val original = coroutineScope {
                List(4) { async { queue.claim(partition) } }.awaitAll().filterNotNull().single()
            }
            original.key shouldBe "A"
            transaction(db) {
                table.update({ table.id eq original.id }) { it[nextAttempt] = OffsetDateTime.now(UTC).minusMinutes(1) }
            }
            val retry = requireNotNull(queue.claim(partition))
            assertSoftly {
                retry.id shouldBe original.id
                retry.attempt shouldBe 2
                queue.owns(original) shouldBe false
                queue.finish(original, DeliveryResult.SENT) shouldBe false
                queue.finish(retry, DeliveryResult.SENT) shouldBe true
            }
            val next = requireNotNull(queue.claim(partition))
            assertSoftly {
                next.key shouldBe "A"
                next.payload shouldBe null
            }
        }

        test("backoff and exhausted attempts block only successors of that key, including after cleanup") {
            val partition = 0
            transaction(db) {
                table.append("A", "first")
                table.append("A", "second")
                table.append("B", "unrelated")
                table.update { it[table.partition] = partition }
            }
            val first = requireNotNull(queue.claim(partition))
            queue.finish(first, DeliveryResult.UNKNOWN) shouldBe true
            val other = requireNotNull(queue.claim(partition))
            other.key shouldBe "B"
            queue.finish(other, DeliveryResult.SENT) shouldBe true
            transaction(db) {
                table.update({ table.id eq first.id }) {
                    it[attempt] = 9
                    it[nextAttempt] = OffsetDateTime.now(UTC).minusMinutes(1)
                }
            }
            requireNotNull(queue.claim(partition)).attempt shouldBe 10
            transaction(db) {
                table.update({ table.id eq first.id }) { it[nextAttempt] = OffsetDateTime.now(UTC).minusMinutes(1) }
            }
            queue.claim(partition) shouldBe null
            queue.claim(partition) shouldBe null
            transaction(db) { table.update { it[createdAt] = OffsetDateTime.now(UTC).minusDays(200) } }
            queue.cleanup() shouldBe 0
            transaction(db) {
                table.update({ table.id eq other.id }) { it[sentAt] = OffsetDateTime.now(UTC).minusDays(181) }
            }
            queue.cleanup() shouldBe 1
            val stats = queue.stats()
            assertSoftly {
                stats.failed shouldBe 1L
                stats.pending shouldBe 1L
            }
            transaction(db) {
                table.update({ table.id eq first.id }) {
                    it[state] = DeliveryState.READY
                    it[attempt] = 0
                    it[nextAttempt] = OffsetDateTime.now(UTC).minusSeconds(1)
                    it[lastFailure] = null
                }
            }
            val requeued = requireNotNull(queue.claim(partition))
            requeued.id shouldBe first.id
            queue.finish(requeued, DeliveryResult.SENT) shouldBe true
            queue.claim(partition)?.payload?.decodeToString() shouldBe "second"
        }
    })

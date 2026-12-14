package no.nav.syfo.person.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.changeFnr
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.insertPerson
import no.nav.syfo.removeIdents
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.SchemaUtils.checkMappingConsistence
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.Connection
import java.time.OffsetDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ExposedPersonRegistrationTest :
    FunSpec({
        val registration = ExposedPersonRegistration()
        val (ada, bob, adaOldFnr) = faker.distinctFnrs(3)

        beforeTest {
            TestDB.clearAllData()
        }

        test("PersonTable mapping matches the database schema") {
            transaction(TestDB.exposedDatabase) {
                checkMappingConsistence(PersonTable, withLogs = true) shouldBe emptyList()
            }
        }

        test("registers each new fnr once as a pending person with the fnr as its current ident") {
            repeat(2) { registerMissing(registration, listOf(ada, bob, ada)) }

            assertSoftly {
                personCount() shouldBe 2
                idents() shouldBe mapOf(
                    ada to Ident(personFnr = ada, status = PersonStatus.PENDING, fornavn = null),
                    bob to Ident(personFnr = bob, status = PersonStatus.PENDING, fornavn = null),
                )
            }
        }

        test("does not register a person again for its old or its new fnr") {
            changeFnr(insertPerson(adaOldFnr, status = PersonStatus.ENRICHED, firstName = "Ada"), newFnr = ada)

            registerMissing(registration, listOf(ada, adaOldFnr, bob))

            assertSoftly {
                personCount() shouldBe 2
                idents() shouldBe mapOf(
                    ada to Ident(personFnr = adaOldFnr, status = PersonStatus.ENRICHED, fornavn = "Ada"),
                    adaOldFnr to Ident(personFnr = adaOldFnr, status = PersonStatus.ENRICHED, fornavn = "Ada", isCurrent = false),
                    bob to Ident(personFnr = bob, status = PersonStatus.PENDING, fornavn = null),
                )
            }
        }

        test("gives a person stored without an ident its fnr as current ident instead of creating another person") {
            removeIdents(insertPerson(ada, status = PersonStatus.ENRICHED, firstName = "Ada"))

            registerMissing(registration, listOf(ada))

            assertSoftly {
                personCount() shouldBe 1
                idents() shouldBe mapOf(ada to Ident(personFnr = ada, status = PersonStatus.ENRICHED, fornavn = "Ada"))
            }
        }

        test("a concurrent registration of the same fnr waits for the first one and reuses its person") {
            val firstRegistered = CountDownLatch(1)
            val commitFirst = CountDownLatch(1)
            val failures = mutableListOf<Throwable>()
            val first = thread {
                runCatching {
                    readCommittedTransaction {
                        registration.registerMissing(listOf(PersonalIdentificationNumber(ada)))
                        firstRegistered.countDown()
                        commitFirst.await(10, TimeUnit.SECONDS)
                    }
                }.onFailure { synchronized(failures) { failures += it } }
            }
            firstRegistered.await(10, TimeUnit.SECONDS) shouldBe true
            val second = thread {
                runCatching { registerMissing(registration, listOf(ada)) }
                    .onFailure { synchronized(failures) { failures += it } }
            }

            awaitTransactionWaitingForLock()
            commitFirst.countDown()
            first.join()
            second.join()

            assertSoftly {
                failures.map(Throwable::toString) shouldBe emptyList()
                personCount() shouldBe 1
                idents() shouldBe mapOf(ada to Ident(personFnr = ada, status = PersonStatus.PENDING, fornavn = null))
            }
        }

        test("does nothing for an empty list") {
            registerMissing(registration, emptyList())

            personCount() shouldBe 0
        }

        test("rolls back with the caller's transaction") {
            shouldThrow<CallerFailed> {
                readCommittedTransaction {
                    registration.registerMissing(listOf(PersonalIdentificationNumber(ada)))
                    throw CallerFailed()
                }
            }

            assertSoftly {
                personCount() shouldBe 0
                idents() shouldBe emptyMap()
            }
        }

        test("fails outside a transaction instead of committing on its own") {
            shouldThrow<IllegalStateException> {
                registration.registerMissing(listOf(PersonalIdentificationNumber(ada)))
            }

            personCount() shouldBe 0
        }
    })

private class CallerFailed : RuntimeException()

/** An ident with the person it belongs to. */
private data class Ident(val personFnr: String?, val status: PersonStatus, val fornavn: String?, val isCurrent: Boolean = true)

/** Server sessions, to see when a transaction waits for a lock that another transaction holds. */
private object PgStatActivity : Table("pg_stat_activity") {
    val waitEventType = text("wait_event_type").nullable()
    val transactionStart = timestampWithTimeZone("xact_start")
}

/** Runs [block] with READ_COMMITTED and without Exposed's retries, so a failed concurrent insert is not hidden. */
private fun <T> readCommittedTransaction(block: JdbcTransaction.() -> T): T = transaction(TestDB.exposedDatabase, transactionIsolation = Connection.TRANSACTION_READ_COMMITTED) {
    maxAttempts = 1
    block()
}

private fun registerMissing(registration: ExposedPersonRegistration, fnrs: List<String>) = readCommittedTransaction {
    registration.registerMissing(fnrs.map(::PersonalIdentificationNumber))
}

internal fun awaitTransactionWaitingForLock(): OffsetDateTime {
    repeat(100) {
        val waiting = transaction(TestDB.exposedDatabase) {
            PgStatActivity.selectAll().where { PgStatActivity.waitEventType eq "Lock" }.firstOrNull()?.get(PgStatActivity.transactionStart)
        }
        if (waiting != null) return waiting
        Thread.sleep(50)
    }
    error("No transaction waited for a lock within 5 seconds")
}

private fun personCount(): Long = transaction(TestDB.exposedDatabase) { PersonTable.selectAll().count() }

private fun idents(): Map<String, Ident> = transaction(TestDB.exposedDatabase) {
    (PersonIdentificationTable innerJoin PersonTable).selectAll().associate {
        it[PersonIdentificationTable.fnr] to Ident(
            personFnr = it[PersonTable.fnr],
            status = PersonStatus.valueOf(it[PersonTable.status]),
            fornavn = it[PersonTable.fornavn],
            isCurrent = it[PersonIdentificationTable.isCurrent],
        )
    }
}

package no.nav.syfo.platform.database

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import no.nav.syfo.TestDB
import no.nav.syfo.faker
import no.nav.syfo.sykmelding.infrastructure.SendtSykmeldingTable
import org.flywaydb.core.api.FlywayException
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.SQLException
import java.time.LocalDate
import java.util.UUID
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase

class DatabaseTest :
    FunSpec({
        test("a unique violation does not put the conflicting fnr in the exception") {
            val fnr = faker.fnr()
            val orgnummer = faker.orgnummer()
            val database = Database(TestDB.databaseConfig)
            val exposedDatabase = ExposedDatabase.connect(datasource = database.dataSource)
            try {
                val failure = shouldThrow<ExposedSQLException> {
                    transaction(exposedDatabase) {
                        maxAttempts = 1
                        repeat(2) {
                            SendtSykmeldingTable.insert {
                                it[sykmeldingId] = UUID.randomUUID()
                                it[SendtSykmeldingTable.fnr] = fnr
                                it[SendtSykmeldingTable.orgnummer] = orgnummer
                                it[fom] = LocalDate.now()
                                it[tom] = LocalDate.now()
                            }
                        }
                    }
                }

                failure.sqlState shouldBe "23505"
                failure.stackTraceToString() shouldNotContain fnr
            } finally {
                TransactionManager.closeAndUnregister(exposedDatabase)
                database.dataSource.close()
            }
        }

        test("a failing migration does not put the offending fnr in the exception") {
            val fnr = faker.fnr()
            val flyway = flywayConfiguration(TestDB.createEmptyDatabase())
                .locations("classpath:flyway-error-detail")
                .placeholders(mapOf("fnr" to fnr))
                .load()

            val failure = shouldThrow<FlywayException> { flyway.migrate() }

            assertSoftly {
                generateSequence<Throwable>(failure) { it.cause }.filterIsInstance<SQLException>().map { it.sqlState }.toList() shouldContain "23505"
                failure.stackTraceToString() shouldNotContain fnr
            }
        }
    })

package no.nav.syfo.narmestelederrelasjon.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.string.shouldNotContain
import no.nav.syfo.TestDB
import no.nav.syfo.faker
import no.nav.syfo.platform.database.DatabaseConfig
import no.nav.syfo.platform.database.runFlywayMigrations
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.SQLException
import java.time.OffsetDateTime
import java.util.UUID
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase

class ValidateRelationForeignKeysMigrationTest :
    FunSpec({
        test("a relation fnr without an ident fails V42 without putting the fnr in the exception") {
            val config = TestDB.createEmptyDatabase()
            val fnr = faker.fnr()
            migrateToBeforeRelationForeignKeys(config)
            insertRelationWithoutIdent(config, fnr)

            val failure = shouldThrow<FlywayException> { runFlywayMigrations(config) }

            assertSoftly {
                generateSequence<Throwable>(failure) { it.cause }.filterIsInstance<SQLException>().map { it.sqlState }.toList() shouldContain "23503"
                failure.stackTraceToString() shouldNotContain fnr
            }
        }
    })

/** V37 adds the relation foreign keys as NOT VALID, so a relation fnr without an ident fails only V42's validation. */
private fun migrateToBeforeRelationForeignKeys(config: DatabaseConfig) {
    Flyway.configure()
        // Without it, CREATE INDEX CONCURRENTLY in V30 waits forever for Flyway's own lock transaction.
        .configuration(mapOf("flyway.postgresql.transactional.lock" to "false"))
        .dataSource(config.jdbcUrl, config.username, config.password)
        .target("36")
        .load()
        .migrate()
}

private fun insertRelationWithoutIdent(config: DatabaseConfig, fnr: String) {
    val database = ExposedDatabase.connect(url = config.jdbcUrl, user = config.username, password = config.password)
    try {
        transaction(database) {
            NarmestelederTable.insert {
                it[narmestelederId] = UUID.randomUUID()
                it[orgnummer] = faker.orgnummer()
                it[sykmeldtFnr] = fnr
                it[narmestelederFnr] = fnr
                it[narmestelederTelefonnummer] = faker.mobilnummer()
                it[narmestelederEpost] = faker.email()
                it[aktivFom] = OffsetDateTime.now()
            }
        }
    } finally {
        TransactionManager.closeAndUnregister(database)
    }
}

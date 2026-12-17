package no.nav.syfo.sykmelding.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.faker
import org.jetbrains.exposed.v1.jdbc.SchemaUtils.checkMappingConsistence
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

class NarmestelederConfirmationTableTest :
    FunSpec({
        beforeTest {
            TestDB.clearAllData()
        }

        test("mapping matches the database schema") {
            transaction(TestDB.exposedDatabase) {
                checkMappingConsistence(NarmestelederConfirmationTable, withLogs = true) shouldBe emptyList()
            }
        }

        test("round-trips through the table mapping without a sykmelding row or a registered person") {
            transaction(TestDB.exposedDatabase) {
                insertConfirmation()

                val row = NarmestelederConfirmationTable.selectAll().single()
                assertSoftly {
                    row[NarmestelederConfirmationTable.sykmeldingId] shouldBe SYKMELDING_ID
                    row[NarmestelederConfirmationTable.fnr] shouldBe FNR
                    row[NarmestelederConfirmationTable.orgnummer] shouldBe ORGNUMMER
                    row[NarmestelederConfirmationTable.confirmedAt].toInstant() shouldBe CONFIRMED_AT.toInstant()
                }
            }
        }
    })

private val FNR = faker.fnr()
private val ORGNUMMER = faker.orgnummer()
private val SYKMELDING_ID = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e")
private val CONFIRMED_AT = OffsetDateTime.of(2026, 11, 2, 10, 15, 30, 123_456_000, ZoneOffset.ofHours(1))

private fun insertConfirmation() = NarmestelederConfirmationTable.insert {
    it[sykmeldingId] = SYKMELDING_ID
    it[fnr] = FNR
    it[orgnummer] = ORGNUMMER
    it[confirmedAt] = CONFIRMED_AT
}

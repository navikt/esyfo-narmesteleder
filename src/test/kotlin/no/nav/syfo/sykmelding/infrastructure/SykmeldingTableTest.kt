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
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

class SykmeldingTableTest :
    FunSpec({
        beforeTest {
            TestDB.clearAllData()
        }

        test("mapping matches the database schema") {
            transaction(TestDB.exposedDatabase) {
                checkMappingConsistence(SykmeldingTable, withLogs = true) shouldBe emptyList()
            }
        }

        test("round-trips through the table mapping for an fnr without a registered person") {
            transaction(TestDB.exposedDatabase) {
                insertSykmelding()

                val row = SykmeldingTable.selectAll().single()
                assertSoftly {
                    row[SykmeldingTable.sykmeldingId] shouldBe SYKMELDING_ID
                    row[SykmeldingTable.fnr] shouldBe FNR
                    row[SykmeldingTable.orgnummer] shouldBe ORGNUMMER
                    row[SykmeldingTable.sentAt].toInstant() shouldBe SENT_AT.toInstant()
                    row[SykmeldingTable.maxTom] shouldBe MAX_TOM
                    row[SykmeldingTable.sourcePartition] shouldBe 1
                    row[SykmeldingTable.sourceOffset] shouldBe 42L
                }
            }
        }
    })

private val FNR = faker.fnr()
private val ORGNUMMER = faker.orgnummer()
private val SYKMELDING_ID = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e")
private val SENT_AT = OffsetDateTime.of(2026, 11, 2, 10, 15, 30, 123_456_000, ZoneOffset.ofHours(1))
private val MAX_TOM = LocalDate.of(2026, 11, 30)

private fun insertSykmelding() = SykmeldingTable.insert {
    it[sykmeldingId] = SYKMELDING_ID
    it[fnr] = FNR
    it[orgnummer] = ORGNUMMER
    it[sentAt] = SENT_AT
    it[maxTom] = MAX_TOM
    it[sourcePartition] = 1
    it[sourceOffset] = 42L
}

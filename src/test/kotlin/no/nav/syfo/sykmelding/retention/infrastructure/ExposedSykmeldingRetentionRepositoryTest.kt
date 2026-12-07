package no.nav.syfo.sykmelding.retention.infrastructure

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.faker
import no.nav.syfo.sykmelding.infrastructure.SendtSykmeldingTable
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.LocalDate
import java.util.UUID

class ExposedSykmeldingRetentionRepositoryTest :
    FunSpec({
        val repository = ExposedSykmeldingRetentionRepository(TestDB.exposedDatabase)
        val cutoff = LocalDate.parse("2025-03-01")

        beforeTest {
            TestDB.clearAllData()
        }

        fun insert(tom: LocalDate) {
            transaction(TestDB.exposedDatabase) {
                SendtSykmeldingTable.insert {
                    it[sykmeldingId] = UUID.randomUUID()
                    it[orgnummer] = faker.orgnummer()
                    it[fnr] = faker.fnr()
                    it[fom] = tom.minusDays(10)
                    it[SendtSykmeldingTable.tom] = tom
                }
            }
        }

        test("deletes only rows strictly before the cutoff") {
            insert(cutoff.minusDays(1))
            insert(cutoff)
            insert(cutoff.plusDays(1))

            repository.deleteBefore(cutoff, batchSize = 10) shouldBe 1

            transaction(TestDB.exposedDatabase) {
                SendtSykmeldingTable.selectAll().count() shouldBe 2
            }
        }

        test("deletes bounded batches until all qualifying rows have been removed") {
            insert(cutoff.minusDays(3))
            insert(cutoff.minusDays(2))
            insert(cutoff.minusDays(1))

            repository.deleteBefore(cutoff, batchSize = 2) shouldBe 2
            repository.deleteBefore(cutoff, batchSize = 2) shouldBe 1
            repository.deleteBefore(cutoff, batchSize = 2) shouldBe 0
        }
    })

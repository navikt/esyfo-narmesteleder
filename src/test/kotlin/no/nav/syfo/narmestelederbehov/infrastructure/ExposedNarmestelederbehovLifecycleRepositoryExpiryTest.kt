package no.nav.syfo.narmestelederbehov.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.faker
import no.nav.syfo.narmestelederbehov.domain.BehovStatus
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class ExposedNarmestelederbehovLifecycleRepositoryExpiryTest :
    FunSpec({
        val repository = ExposedNarmestelederbehovLifecycleRepository(TestDB.exposedDatabase)

        beforeTest {
            TestDB.clearAllData()
        }

        fun storedStatus(id: UUID) = requireNotNull(findStoredNarmestelederbehov(id)).behovStatus

        test("expires only open behov whose sendt sykmelding for the same employee and organization has tom strictly before the cutoff") {
            val cutoff = LocalDate.parse("2026-03-01")
            val openStatuses = listOf(BehovStatus.BEHOV_CREATED, BehovStatus.DIALOGPORTEN_STATUS_SET_REQUIRES_ATTENTION)
            val organization = faker.orgnummer()
            val byStatus = BehovStatus.entries.zip(faker.distinctFnrs(BehovStatus.entries.size)) { status, employee ->
                insertSendtSykmelding(employee, organization, tom = cutoff.minusDays(1))
                status to insertNarmestelederbehov(sykmeldtFnr = employee, orgnummer = organization, behovStatus = status).id
            }.toMap()
            val (tomAtCutoffEmployee, otherOrganizationEmployee, withoutSykmeldingEmployee) = faker.distinctFnrs(3)
            insertSendtSykmelding(tomAtCutoffEmployee, organization, tom = cutoff)
            val tomAtCutoff = insertNarmestelederbehov(sykmeldtFnr = tomAtCutoffEmployee, orgnummer = organization)
            insertSendtSykmelding(otherOrganizationEmployee, organization, tom = cutoff.minusDays(1))
            val otherOrganization = insertNarmestelederbehov(sykmeldtFnr = otherOrganizationEmployee, orgnummer = faker.orgnummer())
            val withoutSykmelding = insertNarmestelederbehov(sykmeldtFnr = withoutSykmeldingEmployee, orgnummer = organization)

            repository.expireBehov(cutoff, limit = 500) shouldBe openStatuses.size

            assertSoftly {
                byStatus.forEach { (status, id) ->
                    val expected = if (status in openStatuses) BehovStatus.BEHOV_EXPIRED else status
                    storedStatus(id) shouldBe expected
                }
                listOf(tomAtCutoff, otherOrganization, withoutSykmelding).forEach {
                    storedStatus(it.id) shouldBe BehovStatus.BEHOV_CREATED
                }
            }
            repository.expireBehov(cutoff, limit = 500) shouldBe 0
        }

        test("expires the oldest open behov first in bounded batches") {
            val cutoff = LocalDate.parse("2026-03-01")
            val created = Instant.parse("2025-01-01T00:00:00Z")
            val organization = faker.orgnummer()
            val ids = (1..3).map { suffix ->
                val employee = faker.fnr()
                insertSendtSykmelding(employee, organization, tom = cutoff.minusDays(10))
                insertNarmestelederbehov(
                    sykmeldtFnr = employee,
                    orgnummer = organization,
                    created = created.minusSeconds(suffix.toLong()),
                ).id
            }

            repository.expireBehov(cutoff, limit = 2) shouldBe 2

            ids.map(::storedStatus) shouldBe listOf(BehovStatus.BEHOV_CREATED, BehovStatus.BEHOV_EXPIRED, BehovStatus.BEHOV_EXPIRED)
            transaction(TestDB.exposedDatabase) {
                ids.map { id ->
                    DialogDispatchTable.selectAll().where { DialogDispatchTable.behovId eq id }.single()[DialogDispatchTable.revision]
                } shouldBe listOf(1L, 2L, 2L)
            }
            repository.expireBehov(cutoff, limit = 2) shouldBe 1
            repository.expireBehov(cutoff, limit = 2) shouldBe 0
            transaction(TestDB.exposedDatabase) {
                DialogDispatchTable.selectAll().map { it[DialogDispatchTable.revision] } shouldBe listOf(2L, 2L, 2L)
            }
        }
    })

private object SendtSykmeldingSeedTable : Table("sendt_sykmelding") {
    val sykmeldingId = javaUUID("sykmelding_id")
    val orgnummer = varchar("orgnummer", 9)
    val fnr = text("fnr")
    val fom = date("fom")
    val tom = date("tom")
}

private fun insertSendtSykmelding(employee: String, organization: String, tom: LocalDate) {
    transaction(TestDB.exposedDatabase) {
        SendtSykmeldingSeedTable.insert {
            it[sykmeldingId] = UUID.randomUUID()
            it[orgnummer] = organization
            it[fnr] = employee
            it[fom] = tom.minusDays(14)
            it[SendtSykmeldingSeedTable.tom] = tom
        }
    }
}

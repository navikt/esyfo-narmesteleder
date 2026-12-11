package no.nav.syfo.narmestelederstatistikk.infrastructure

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.changeFnr
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.insertPerson
import no.nav.syfo.narmestelederbehov.domain.BehovStatus
import no.nav.syfo.narmestelederbehov.infrastructure.openNarmestelederbehovStatuses
import no.nav.syfo.narmestelederstatistikk.application.Narmestelederstatistikk
import no.nav.syfo.registerPersons
import org.jetbrains.exposed.v1.core.ColumnType
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.postgresql.util.PGobject
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private val fixedClock = Clock.fixed(Instant.parse("2026-02-01T12:00:00Z"), ZoneOffset.UTC)
private val now = OffsetDateTime.now(fixedClock)
private val today = now.toLocalDate()
private val organizationNumber = OrganizationNumber(faker.orgnummer())
private val OTHER_ORGANIZATION = faker.orgnummer()
private val managerIdent = faker.fnr()

class ExposedNarmestelederstatistikkRepositoryTest :
    FunSpec({
        val repository = ExposedNarmestelederstatistikkRepository(TestDB.exposedDatabase, fixedClock)

        beforeTest {
            TestDB.clearAllData()
        }

        test("counts unique employees in each published statistic category") {
            val (openBehovEmployee, fulfilledBehovEmployee, otherOrganizationBehovEmployee) = faker.distinctFnrs(3)
            val (sickEmployee, revokedSykmeldingEmployee, endedEmployee, futureEmployee, otherOrganizationEmployee) = faker.distinctFnrs(5)
            insertBehov(openBehovEmployee, BehovStatus.BEHOV_CREATED)
            insertBehov(openBehovEmployee, BehovStatus.DIALOGPORTEN_STATUS_SET_COMPLETED)
            insertBehov(fulfilledBehovEmployee, BehovStatus.BEHOV_FULFILLED)
            insertBehov(otherOrganizationBehovEmployee, BehovStatus.BEHOV_CREATED, OTHER_ORGANIZATION)
            insertRelation(sickEmployee)
            insertRelation(sickEmployee)
            insertRelation(revokedSykmeldingEmployee)
            insertRelation(endedEmployee, activeTo = now.minusDays(1))
            insertRelation(futureEmployee, activeFrom = now.plusDays(1))
            insertRelation(otherOrganizationEmployee, organization = OTHER_ORGANIZATION)
            insertSykmelding(sickEmployee, to = today)
            insertSykmelding(revokedSykmeldingEmployee, to = today.plusDays(1), revokedDate = today.minusDays(1))

            repository.countFor(organizationNumber) shouldBe Narmestelederstatistikk(1, 1, 1)
        }

        test("returns zero for an empty organization") {
            repository.countFor(organizationNumber) shouldBe Narmestelederstatistikk(0, 0, 0)
        }

        test("counts one active behov alongside repeated history and duplicate relations") {
            val (behovEmployee, sickEmployee, otherEmployee) = faker.distinctFnrs(3)
            insertBehov(behovEmployee, BehovStatus.BEHOV_CREATED)
            repeat(2) {
                insertBehov(behovEmployee, BehovStatus.BEHOV_FULFILLED)
                insertRelation(sickEmployee)
                insertRelation(otherEmployee)
            }
            insertSykmelding(sickEmployee, to = today)

            repository.countFor(organizationNumber) shouldBe Narmestelederstatistikk(1, 1, 1)
        }

        test("excludes other organizations and correlates sykmelding by employee and organization") {
            val (behovEmployee, otherOrganizationEmployee, otherOrganizationSykmeldingEmployee, sykmeldingOnlyEmployee) = faker.distinctFnrs(4)
            insertBehov(behovEmployee, BehovStatus.BEHOV_CREATED, OTHER_ORGANIZATION)
            insertRelation(otherOrganizationEmployee, organization = OTHER_ORGANIZATION)
            insertSykmelding(otherOrganizationEmployee, organization = OTHER_ORGANIZATION)
            insertRelation(otherOrganizationSykmeldingEmployee)
            insertSykmelding(otherOrganizationSykmeldingEmployee, organization = OTHER_ORGANIZATION)
            insertSykmelding(sykmeldingOnlyEmployee)

            repository.countFor(organizationNumber) shouldBe Narmestelederstatistikk(0, 0, 1)
        }

        test("excludes ended and future relations but includes a relation starting exactly now") {
            val (endedEmployee, endingNowEmployee, endingTomorrowEmployee, futureEmployee, startingNowEmployee) = faker.distinctFnrs(5)
            insertRelation(endedEmployee, activeTo = now.minusSeconds(1))
            insertRelation(endingNowEmployee, activeTo = now)
            insertRelation(endingTomorrowEmployee, activeTo = now.plusDays(1))
            insertRelation(futureEmployee, activeFrom = now.plusSeconds(1))
            insertRelation(startingNowEmployee, activeFrom = now)

            repository.countFor(organizationNumber) shouldBe Narmestelederstatistikk(0, 0, 1)
        }

        test("includes sykmelding ending today and excludes one ending yesterday") {
            val (endingTodayEmployee, endedYesterdayEmployee) = faker.distinctFnrs(2)
            insertRelation(endingTodayEmployee)
            insertRelation(endedYesterdayEmployee)
            insertSykmelding(endingTodayEmployee, to = today)
            insertSykmelding(endedYesterdayEmployee, to = today.minusDays(1))

            repository.countFor(organizationNumber) shouldBe Narmestelederstatistikk(0, 1, 1)
        }

        test("includes revocation today or later but excludes revocation before today") {
            val (revokedTodayEmployee, revokedYesterdayEmployee, revokedTomorrowEmployee) = faker.distinctFnrs(3)
            insertRelation(revokedTodayEmployee)
            insertRelation(revokedYesterdayEmployee)
            insertRelation(revokedTomorrowEmployee)
            insertSykmelding(revokedTodayEmployee, revokedDate = today)
            insertSykmelding(revokedYesterdayEmployee, revokedDate = today.minusDays(1))
            insertSykmelding(revokedTomorrowEmployee, revokedDate = today.plusDays(1))

            repository.countFor(organizationNumber) shouldBe Narmestelederstatistikk(0, 2, 1)
        }

        test("counts a person once across all of the person's fnr") {
            val (oldFnr, newFnr) = faker.distinctFnrs(2)
            changeFnr(insertPerson(oldFnr), newFnr)
            insertBehov(oldFnr, BehovStatus.BEHOV_CREATED)
            insertBehov(newFnr, BehovStatus.BEHOV_CREATED)
            insertRelation(oldFnr)
            insertRelation(newFnr)

            repository.countFor(organizationNumber) shouldBe Narmestelederstatistikk(1, 0, 1)
        }

        test("counts only open behov statuses") {
            BehovStatus.entries.zip(faker.distinctFnrs(BehovStatus.entries.size)) { status, employee ->
                insertBehov(employee, status)
            }

            repository.countFor(organizationNumber) shouldBe Narmestelederstatistikk(openNarmestelederbehovStatuses.size.toLong(), 0, 0)
        }
    })

private object NarmestelederbehovSeedTable : Table("nl_behov") {
    val orgnummer = varchar("orgnummer", 9)
    val sykmeldtFnr = varchar("sykemeldt_fnr", 11)
    val behovStatus = registerColumn("behov_status", BehovStatusSeedColumnType())
}

private class BehovStatusSeedColumnType : ColumnType<BehovStatus>() {
    override fun sqlType(): String = "BEHOV_STATUS"

    override fun valueFromDB(value: Any): BehovStatus = BehovStatus.valueOf(value.toString())

    override fun notNullValueToDB(value: BehovStatus): Any = PGobject().apply {
        type = sqlType()
        this.value = value.name
    }
}

private fun insertBehov(
    employeeIdent: String,
    status: BehovStatus,
    organization: String = organizationNumber.value,
) {
    transaction(TestDB.exposedDatabase) {
        NarmestelederbehovSeedTable.insert {
            it[orgnummer] = organization
            it[sykmeldtFnr] = employeeIdent
            it[behovStatus] = status
        }
    }
}

private object NarmestelederSeedTable : Table("narmeste_leder") {
    val narmestelederId = javaUUID("narmeste_leder_id")
    val orgnummer = varchar("orgnummer", 9)
    val sykmeldtFnr = varchar("sykmeldt_fnr", 11)
    val narmestelederFnr = varchar("narmeste_leder_fnr", 11)
    val narmestelederTelefonnummer = varchar("narmeste_leder_telefonnummer", 255)
    val narmestelederEpost = varchar("narmeste_leder_epost", 255)
    val aktivFom = timestampWithTimeZone("aktiv_fom")
    val aktivTom = timestampWithTimeZone("aktiv_tom").nullable()
}

private fun insertRelation(
    employeeIdent: String,
    organization: String = organizationNumber.value,
    activeFrom: OffsetDateTime = now.minusDays(1),
    activeTo: OffsetDateTime? = null,
) {
    transaction(TestDB.exposedDatabase) {
        registerPersons(employeeIdent, managerIdent)
        NarmestelederSeedTable.insert {
            it[narmestelederId] = UUID.randomUUID()
            it[orgnummer] = organization
            it[sykmeldtFnr] = employeeIdent
            it[narmestelederFnr] = managerIdent
            it[narmestelederTelefonnummer] = "99999999"
            it[narmestelederEpost] = "manager@example.com"
            it[aktivFom] = activeFrom
            it[aktivTom] = activeTo
        }
    }
}

private object SendtSykmeldingSeedTable : Table("sendt_sykmelding") {
    val sykmeldingId = javaUUID("sykmelding_id")
    val orgnummer = varchar("orgnummer", 9)
    val syketilfelleStartDato = date("syketilfelle_startdato").nullable()
    val fnr = text("fnr")
    val fom = date("fom")
    val tom = date("tom")
    val revokedDate = date("revoked_date").nullable()
}

private fun insertSykmelding(
    employeeIdent: String,
    organization: String = organizationNumber.value,
    to: LocalDate = today.plusDays(1),
    revokedDate: LocalDate? = null,
) {
    transaction(TestDB.exposedDatabase) {
        SendtSykmeldingSeedTable.insert {
            it[sykmeldingId] = UUID.randomUUID()
            it[orgnummer] = organization
            it[syketilfelleStartDato] = to.minusDays(10)
            it[fnr] = employeeIdent
            it[fom] = to.minusDays(20)
            it[tom] = to
            it[SendtSykmeldingSeedTable.revokedDate] = revokedDate
        }
    }
}

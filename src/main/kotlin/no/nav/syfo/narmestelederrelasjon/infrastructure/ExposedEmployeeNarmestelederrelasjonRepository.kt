package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.employee.EmployeeNarmestelederrelasjon
import no.nav.syfo.narmestelederrelasjon.application.employee.EmployeeNarmestelederrelasjonRepository
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.compoundAnd
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.select
import java.time.Clock
import java.time.OffsetDateTime

class ExposedEmployeeNarmestelederrelasjonRepository(
    private val database: Database,
    private val clock: Clock = Clock.systemUTC(),
) : EmployeeNarmestelederrelasjonRepository {
    override suspend fun findActive(
        employeeIdent: PersonalIdentificationNumber,
        organizationNumber: OrganizationNumber?,
    ): List<EmployeeNarmestelederrelasjon> = database.ioTransaction {
        NarmestelederTable
            .join(
                otherTable = ManagerPersonTable,
                joinType = JoinType.LEFT,
                onColumn = NarmestelederTable.narmestelederFnr,
                otherColumn = ManagerPersonTable.fnr,
            )
            .select(
                listOf(
                    NarmestelederTable.narmestelederId,
                    NarmestelederTable.orgnummer,
                    NarmestelederTable.aktivFom,
                    NarmestelederTable.narmestelederEpost,
                    NarmestelederTable.narmestelederTelefonnummer,
                    ManagerPersonTable.fornavn,
                    ManagerPersonTable.mellomnavn,
                    ManagerPersonTable.etternavn,
                ),
            )
            .where {
                listOfNotNull(
                    NarmestelederTable.sykmeldtFnr eq employeeIdent.value,
                    NarmestelederTable.aktivTom.isNull(),
                    NarmestelederTable.aktivFom lessEq OffsetDateTime.now(clock),
                    organizationNumber?.let { NarmestelederTable.orgnummer eq it.value },
                ).compoundAnd()
            }
            .orderBy(
                NarmestelederTable.orgnummer to SortOrder.ASC,
                NarmestelederTable.aktivFom to SortOrder.DESC,
                NarmestelederTable.id to SortOrder.ASC,
            )
            .map { row ->
                EmployeeNarmestelederrelasjon(
                    id = row[NarmestelederTable.narmestelederId],
                    organizationNumber = OrganizationNumber(row[NarmestelederTable.orgnummer]),
                    activeFrom = row[NarmestelederTable.aktivFom].toInstant(),
                    managerFirstName = row[ManagerPersonTable.fornavn],
                    managerMiddleName = row[ManagerPersonTable.mellomnavn],
                    managerLastName = row[ManagerPersonTable.etternavn],
                    managerEmail = row[NarmestelederTable.narmestelederEpost],
                    managerMobile = row[NarmestelederTable.narmestelederTelefonnummer],
                )
            }
    }
}

// Read-only projection of the person module's `person` table for the manager names; use it only in `select`.
private object ManagerPersonTable : Table("person") {
    val fnr = varchar("fnr", 11)
    val fornavn = varchar("fornavn", 255).nullable()
    val mellomnavn = varchar("mellomnavn", 255).nullable()
    val etternavn = varchar("etternavn", 255).nullable()
}

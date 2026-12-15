package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.employee.EmployeeNarmestelederrelasjon
import no.nav.syfo.narmestelederrelasjon.application.employee.EmployeeNarmestelederrelasjonRepository
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.alias
import org.jetbrains.exposed.v1.core.compoundAnd
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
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
        // Includes the requested fnr: the foreign keys are NOT VALID, so a legacy relation may lack an ident row.
        val employeeFnrs = fnrsOfSamePersonAs(employeeIdent) + employeeIdent.value
        val managerPerson = PersonNameTable.alias("manager_person")
        NarmestelederTable
            .leftJoinPersonName(NarmestelederTable.narmestelederFnr, managerPerson)
            .select(
                listOf(
                    NarmestelederTable.narmestelederId,
                    NarmestelederTable.orgnummer,
                    NarmestelederTable.aktivFom,
                    NarmestelederTable.narmestelederEpost,
                    NarmestelederTable.narmestelederTelefonnummer,
                    managerPerson[PersonNameTable.fornavn],
                    managerPerson[PersonNameTable.mellomnavn],
                    managerPerson[PersonNameTable.etternavn],
                ),
            )
            .where {
                listOfNotNull(
                    NarmestelederTable.sykmeldtFnr inList employeeFnrs,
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
                    managerFirstName = row[managerPerson[PersonNameTable.fornavn]],
                    managerMiddleName = row[managerPerson[PersonNameTable.mellomnavn]],
                    managerLastName = row[managerPerson[PersonNameTable.etternavn]],
                    managerEmail = row[NarmestelederTable.narmestelederEpost],
                    managerMobile = row[NarmestelederTable.narmestelederTelefonnummer],
                )
            }
    }
}

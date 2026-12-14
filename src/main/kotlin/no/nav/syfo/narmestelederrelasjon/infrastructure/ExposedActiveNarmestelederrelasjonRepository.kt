package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.ActiveNarmestelederrelasjon
import no.nav.syfo.narmestelederrelasjon.application.ActiveNarmestelederrelasjonRepository
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.select

class ExposedActiveNarmestelederrelasjonRepository(
    private val database: Database,
) : ActiveNarmestelederrelasjonRepository {
    override suspend fun findActive(
        employeeIdent: PersonalIdentificationNumber,
        organizationNumber: OrganizationNumber,
    ): List<ActiveNarmestelederrelasjon> = database.ioTransaction {
        // Includes the requested fnr: the foreign keys are NOT VALID, so a legacy relation may lack an ident row.
        val employeeFnrs = fnrsOfSamePersonAs(employeeIdent) + employeeIdent.value
        NarmestelederTable
            .select(
                NarmestelederTable.sykmeldtFnr,
                NarmestelederTable.narmestelederFnr,
                NarmestelederTable.narmestelederEpost,
                NarmestelederTable.aktivFom,
                NarmestelederTable.narmestelederId,
            )
            .where {
                (NarmestelederTable.sykmeldtFnr inList employeeFnrs) and
                    (NarmestelederTable.orgnummer eq organizationNumber.value) and
                    NarmestelederTable.aktivTom.isNull()
            }
            .orderBy(
                NarmestelederTable.aktivFom to SortOrder.DESC,
                NarmestelederTable.narmestelederId to SortOrder.DESC,
            )
            .map { row ->
                ActiveNarmestelederrelasjon(
                    id = row[NarmestelederTable.narmestelederId],
                    employeeIdent = PersonalIdentificationNumber(row[NarmestelederTable.sykmeldtFnr]),
                    managerIdent = PersonalIdentificationNumber(row[NarmestelederTable.narmestelederFnr]),
                    managerEmail = row[NarmestelederTable.narmestelederEpost],
                    activeFrom = row[NarmestelederTable.aktivFom].toInstant(),
                )
            }
    }
}

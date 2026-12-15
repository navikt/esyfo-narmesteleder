package no.nav.syfo.narmestelederbehov.infrastructure

import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederbehov.application.CreateBehovResult
import no.nav.syfo.narmestelederbehov.application.CreateNarmestelederbehovRepository
import no.nav.syfo.narmestelederbehov.application.EmployeeIdents
import no.nav.syfo.narmestelederbehov.application.ExpireNarmestelederbehovRepository
import no.nav.syfo.narmestelederbehov.application.NewNarmestelederbehov
import no.nav.syfo.narmestelederbehov.domain.BehovStatus
import no.nav.syfo.narmestelederbehov.domain.NarmestelederbehovId
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.core.CustomFunction
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.longParam
import org.jetbrains.exposed.v1.core.stringParam
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insertReturning
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.updateReturning
import java.sql.Connection
import java.time.LocalDate
import java.util.UUID

class ExposedNarmestelederbehovLifecycleRepository(
    private val database: Database,
    private val scheduleDispatch: JdbcTransaction.(UUID) -> Unit = JdbcTransaction::scheduleDialogDispatch,
) : CreateNarmestelederbehovRepository,
    ExpireNarmestelederbehovRepository {
    override suspend fun findOpenFor(idents: EmployeeIdents, organizationNumber: OrganizationNumber): List<NarmestelederbehovId> = database.ioTransaction {
        openNarmestelederbehovIds(idents.all, organizationNumber)
    }

    // Like uq_nl_behov_active_employee_org, but across the person's fnrs: only an open behov conflicts with an open behov.
    // READ_COMMITTED lets the check after the lock see a behov that the previous lock holder committed.
    override suspend fun create(behov: NewNarmestelederbehov, idents: EmployeeIdents): CreateBehovResult = database.ioTransaction(transactionIsolation = Connection.TRANSACTION_READ_COMMITTED) {
        if (behov.status in openNarmestelederbehovStatuses) {
            lockPersonInOrganization(idents.current, behov.employee.organizationNumber)
            if (openNarmestelederbehovIds(idents.all, behov.employee.organizationNumber).isNotEmpty()) return@ioTransaction CreateBehovResult.AlreadyExists
        }

        // The partial unique index on open behov is the only unique constraint besides the generated id, so an ignored
        // insert means an open behov exists on the same fnr, for example when PDL changed the current fnr between two creates.
        NarmestelederbehovTable.insertReturning(returning = listOf(NarmestelederbehovTable.id), ignoreErrors = true) {
            it[orgnummer] = behov.employee.organizationNumber.value
            it[hovedenhetOrgnummer] = behov.mainOrganizationNumber
            it[sykmeldtFnr] = behov.employee.personIdent.value
            it[narmestelederFnr] = behov.manager?.value
            it[behovReason] = behov.reason.name
            it[behovStatus] = behov.status
            it[avbruttNarmestelederId] = behov.revokedRelationId
        }.singleOrNull()
            ?.let {
                val id = it[NarmestelederbehovTable.id]
                scheduleDispatch(id)
                CreateBehovResult.Created(NarmestelederbehovId(id))
            }
            ?: CreateBehovResult.AlreadyExists
    }

    override suspend fun expireBehov(sykmeldingMaxDate: LocalDate, limit: Int): Int = database.ioTransaction(transactionIsolation = Connection.TRANSACTION_READ_COMMITTED) {
        val ids = NarmestelederbehovTable
            .join(
                SendtSykmeldingTomTable,
                JoinType.INNER,
                additionalConstraint = {
                    (NarmestelederbehovTable.sykmeldtFnr eq SendtSykmeldingTomTable.fnr) and
                        (NarmestelederbehovTable.orgnummer eq SendtSykmeldingTomTable.orgnummer)
                },
            )
            .select(NarmestelederbehovTable.id)
            .where {
                (SendtSykmeldingTomTable.tom less sykmeldingMaxDate) and
                    (NarmestelederbehovTable.behovStatus inList openNarmestelederbehovStatuses)
            }
            .orderBy(NarmestelederbehovTable.created to SortOrder.ASC)
            .limit(limit)
            .map { it[NarmestelederbehovTable.id] }

        if (ids.isEmpty()) {
            0
        } else {
            val expired = NarmestelederbehovTable.updateReturning(
                returning = listOf(NarmestelederbehovTable.id),
                where = {
                    (NarmestelederbehovTable.id inList ids) and
                        (NarmestelederbehovTable.behovStatus inList openNarmestelederbehovStatuses)
                },
            ) {
                it[behovStatus] = BehovStatus.BEHOV_EXPIRED
            }.map { it[NarmestelederbehovTable.id] }
            expired.forEach { scheduleDispatch(it) }
            expired.size
        }
    }
}

/**
 * Serializes creates for one person and organization until the transaction ends. Every fnr of the person resolves to
 * the same [current] fnr, so creates on different fnrs take the same lock.
 */
private fun lockPersonInOrganization(current: PersonalIdentificationNumber, organizationNumber: OrganizationNumber) {
    val key = CustomFunction(
        "hashtextextended",
        LongColumnType(),
        stringParam("nl_behov:${current.value}:${organizationNumber.value}"),
        longParam(0),
    )
    Table.Dual.select(CustomFunction("pg_advisory_xact_lock", TextColumnType(), key)).toList()
}

/** Read-only view of the `sendt_sykmelding` columns needed to expire behov. */
private object SendtSykmeldingTomTable : Table("sendt_sykmelding") {
    val fnr = text("fnr")
    val orgnummer = varchar("orgnummer", 9)
    val tom = date("tom")
}

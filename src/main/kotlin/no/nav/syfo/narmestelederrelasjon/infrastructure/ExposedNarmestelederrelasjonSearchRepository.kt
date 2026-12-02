package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.search.LinemanagerSearchCursor
import no.nav.syfo.narmestelederrelasjon.application.search.NarmestelederrelasjonSearchQuery
import no.nav.syfo.narmestelederrelasjon.application.search.NarmestelederrelasjonSearchRepository
import no.nav.syfo.narmestelederrelasjon.application.search.NarmestelederrelasjonSearchRow
import no.nav.syfo.narmestelederrelasjon.application.search.SearchManager
import no.nav.syfo.narmestelederrelasjon.application.search.SearchName
import no.nav.syfo.narmestelederrelasjon.application.search.SearchNarmestelederrelasjon
import no.nav.syfo.narmestelederrelasjon.application.search.SearchPerson
import no.nav.syfo.platform.database.ioTransaction
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.ExpressionWithColumnType
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.LikePattern
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.alias
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.exists
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.lowerCase
import org.jetbrains.exposed.v1.core.notExists
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.select
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime

private const val LIKE_ESCAPE_CHARACTER = '\\'

class ExposedNarmestelederrelasjonSearchRepository(
    private val database: Database,
    private val clock: Clock = Clock.systemUTC(),
) : NarmestelederrelasjonSearchRepository {

    override suspend fun search(query: NarmestelederrelasjonSearchQuery): List<NarmestelederrelasjonSearchRow> {
        val now = OffsetDateTime.now(clock)
        val employeePerson = SearchPersonTable.alias("employee_person")
        val managerPerson = SearchPersonTable.alias("manager_person")
        val employeeFirstNameLower = employeePerson[SearchPersonTable.fornavn].lowerCase()
        val employeeLastNameLower = employeePerson[SearchPersonTable.etternavn].lowerCase()

        return database.ioTransaction {
            val joinedTables = NarmestelederTable
                .join(
                    otherTable = employeePerson,
                    joinType = JoinType.LEFT,
                    onColumn = NarmestelederTable.sykmeldtFnr,
                    otherColumn = employeePerson[SearchPersonTable.fnr],
                )
                .join(
                    otherTable = managerPerson,
                    joinType = JoinType.LEFT,
                    onColumn = NarmestelederTable.narmestelederFnr,
                    otherColumn = managerPerson[SearchPersonTable.fnr],
                )

            joinedTables
                // Keep this projection restricted: index-only scans on person_fnr_names_idx require person columns
                // to be only fornavn, mellomnavn, and etternavn; do not reintroduce selectAll().
                .select(
                    listOf(
                        NarmestelederTable.id,
                        NarmestelederTable.narmestelederId,
                        NarmestelederTable.orgnummer,
                        NarmestelederTable.aktivFom,
                        NarmestelederTable.sykmeldtFnr,
                        NarmestelederTable.narmestelederFnr,
                        NarmestelederTable.narmestelederEpost,
                        NarmestelederTable.narmestelederTelefonnummer,
                        employeePerson[SearchPersonTable.fornavn],
                        employeePerson[SearchPersonTable.mellomnavn],
                        employeePerson[SearchPersonTable.etternavn],
                        employeeFirstNameLower,
                        employeeLastNameLower,
                        managerPerson[SearchPersonTable.fornavn],
                        managerPerson[SearchPersonTable.mellomnavn],
                        managerPerson[SearchPersonTable.etternavn],
                    ),
                )
                .where {
                    query.toWhereClause(
                        now,
                        employeePerson,
                        managerPerson,
                        employeeFirstNameLower,
                        employeeLastNameLower,
                    )
                }
                .orderBy(
                    employeeFirstNameLower to SortOrder.ASC_NULLS_LAST,
                    employeeLastNameLower to SortOrder.ASC_NULLS_LAST,
                    NarmestelederTable.id to SortOrder.ASC,
                )
                .limit(query.pageSize + 1)
                .map { row ->
                    NarmestelederrelasjonSearchRow(
                        cursor = LinemanagerSearchCursor(
                            firstName = row[employeeFirstNameLower],
                            lastName = row[employeeLastNameLower],
                            id = row[NarmestelederTable.id].value,
                        ),
                        linemanager = SearchNarmestelederrelasjon(
                            id = row[NarmestelederTable.narmestelederId],
                            orgNumber = OrganizationNumber(row[NarmestelederTable.orgnummer]),
                            activeFrom = row[NarmestelederTable.aktivFom].toInstant(),
                            employee = SearchPerson(
                                nationalIdentificationNumber = PersonalIdentificationNumber(row[NarmestelederTable.sykmeldtFnr]),
                                name = row.toName(
                                    firstName = employeePerson[SearchPersonTable.fornavn],
                                    middleName = employeePerson[SearchPersonTable.mellomnavn],
                                    lastName = employeePerson[SearchPersonTable.etternavn],
                                ),
                            ),
                            manager = SearchManager(
                                nationalIdentificationNumber = PersonalIdentificationNumber(row[NarmestelederTable.narmestelederFnr]),
                                name = row.toName(
                                    firstName = managerPerson[SearchPersonTable.fornavn],
                                    middleName = managerPerson[SearchPersonTable.mellomnavn],
                                    lastName = managerPerson[SearchPersonTable.etternavn],
                                ),
                                email = row[NarmestelederTable.narmestelederEpost],
                                mobile = row[NarmestelederTable.narmestelederTelefonnummer],
                            ),
                        ),
                    )
                }
        }
    }

    private fun NarmestelederrelasjonSearchQuery.toWhereClause(
        now: OffsetDateTime,
        employeePerson: org.jetbrains.exposed.v1.core.Alias<SearchPersonTable>,
        managerPerson: org.jetbrains.exposed.v1.core.Alias<SearchPersonTable>,
        employeeFirstNameLower: ExpressionWithColumnType<String>,
        employeeLastNameLower: ExpressionWithColumnType<String>,
    ): Op<Boolean> {
        val filters = mutableListOf(
            NarmestelederTable.orgnummer eq orgNumber.value,
            NarmestelederTable.aktivTom.isNull(),
            NarmestelederTable.aktivFom lessEq now,
        )

        managerNationalIdentificationNumber?.let {
            filters.add(NarmestelederTable.narmestelederFnr eq it.value)
        }
        employeeNationalIdentificationNumber?.let {
            filters.add(NarmestelederTable.sykmeldtFnr eq it.value)
        }
        nationalIdentificationNumber?.let {
            filters.add(
                (NarmestelederTable.sykmeldtFnr eq it.value) or
                    (NarmestelederTable.narmestelederFnr eq it.value)
            )
        }
        text?.let {
            filters.add(employeePerson.matchesName(it) or managerPerson.matchesName(it))
        }
        hasActiveSickLeave?.let {
            val activeSykmeldingQuery = activeSykmeldingQuery(now.toLocalDate())
            filters.add(
                if (it) {
                    exists(activeSykmeldingQuery)
                } else {
                    notExists(activeSykmeldingQuery)
                },
            )
        }
        cursor?.let {
            filters.add(
                employeeFirstNameLower.isAfter(
                    lastName = employeeLastNameLower,
                    cursor = it,
                ),
            )
        }

        return filters.reduce(Op<Boolean>::and)
    }

    private fun ExpressionWithColumnType<String>.isAfter(
        lastName: ExpressionWithColumnType<String>,
        cursor: LinemanagerSearchCursor,
    ): Op<Boolean> {
        val afterLastNameAndId = when (val cursorLastName = cursor.lastName) {
            null -> lastName.isNull() and (NarmestelederTable.id greater cursor.id)
            else -> {
                (lastName greater cursorLastName) or
                    lastName.isNull() or
                    ((lastName eq cursorLastName) and (NarmestelederTable.id greater cursor.id))
            }
        }

        return when (val cursorFirstName = cursor.firstName) {
            null -> this.isNull() and afterLastNameAndId
            else -> {
                (this greater cursorFirstName) or
                    this.isNull() or
                    ((this eq cursorFirstName) and afterLastNameAndId)
            }
        }
    }

    private fun activeSykmeldingQuery(today: LocalDate) = SendtSykmeldingTable
        .select(SendtSykmeldingTable.id)
        .where {
            (SendtSykmeldingTable.fnr eq NarmestelederTable.sykmeldtFnr) and
                (SendtSykmeldingTable.orgnummer eq NarmestelederTable.orgnummer) and
                (SendtSykmeldingTable.tom greaterEq today) and
                (SendtSykmeldingTable.revokedDate.isNull() or (SendtSykmeldingTable.revokedDate greaterEq today))
        }

    private fun org.jetbrains.exposed.v1.core.Alias<SearchPersonTable>.matchesName(text: String): Op<Boolean> = text
        .lowercase()
        .split(Regex("\\s+"))
        .map { searchTerm ->
            val pattern = searchTerm.toContainsLikePattern()
            (this[SearchPersonTable.fornavn].lowerCase() like pattern) or
                (this[SearchPersonTable.mellomnavn].lowerCase() like pattern) or
                (this[SearchPersonTable.etternavn].lowerCase() like pattern)
        }.reduce(Op<Boolean>::and)
}

private fun String.toContainsLikePattern(): LikePattern = LikePattern("%", LIKE_ESCAPE_CHARACTER) +
    LikePattern.ofLiteral(this, LIKE_ESCAPE_CHARACTER) +
    LikePattern("%", LIKE_ESCAPE_CHARACTER)

private fun ResultRow.toName(
    firstName: Expression<String?>,
    middleName: Expression<String?>,
    lastName: Expression<String?>,
): SearchName? {
    val resolvedFirstName = this[firstName]
    val resolvedLastName = this[lastName]

    return if (resolvedFirstName != null && resolvedLastName != null) {
        SearchName(
            firstName = resolvedFirstName,
            middleName = this[middleName],
            lastName = resolvedLastName,
        )
    } else {
        null
    }
}

// Read-only projection for the correlated active sykmelding EXISTS query.
private object SendtSykmeldingTable : Table("sendt_sykmelding") {
    val id = integer("id")
    val fnr = text("fnr")
    val orgnummer = varchar("orgnummer", 9)
    val tom = date("tom")
    val revokedDate = date("revoked_date").nullable()
}

// Read-only projection of the person module's `person` table for the employee and manager names that the search matches and returns; use it only in `select`.
private object SearchPersonTable : Table("person") {
    val fnr = varchar("fnr", 11)
    val fornavn = varchar("fornavn", 255).nullable()
    val mellomnavn = varchar("mellomnavn", 255).nullable()
    val etternavn = varchar("etternavn", 255).nullable()
}

package no.nav.syfo.narmestelederrelasjon.infrastructure

import no.nav.syfo.TestDB
import no.nav.syfo.faker
import no.nav.syfo.registerPersons
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/** Registers both fnr as persons, as the Leesah ingestion does, then inserts a row in `narmeste_leder` and returns its database id. */
internal fun insertRelation(
    narmestelederId: UUID = UUID.randomUUID(),
    employeeIdent: String = faker.fnr(),
    managerIdent: String = faker.fnr(),
    organizationNumber: String = faker.orgnummer(),
    activeFrom: OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC).minusDays(1),
    activeTo: OffsetDateTime? = null,
    email: String = "leder@example.com",
    mobile: String = "99999999",
    employerAdvancesPay: Boolean? = null,
): Int = transaction(TestDB.exposedDatabase) {
    registerPersons(employeeIdent, managerIdent)
    NarmestelederTable.insertAndGetId {
        it[NarmestelederTable.narmestelederId] = narmestelederId
        it[orgnummer] = organizationNumber
        it[sykmeldtFnr] = employeeIdent
        it[narmestelederFnr] = managerIdent
        it[narmestelederTelefonnummer] = mobile
        it[narmestelederEpost] = email
        it[arbeidsgiverForskutterer] = employerAdvancesPay
        it[aktivFom] = activeFrom
        it[aktivTom] = activeTo
    }.value
}

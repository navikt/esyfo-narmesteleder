package no.nav.syfo.narmestelederrelasjon.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.leesah.NarmestelederrelasjonUpsert
import no.nav.syfo.registerPersons
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.SchemaUtils.checkMappingConsistence
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

class NarmestelederTableUpsertTest :
    FunSpec({
        beforeTest {
            TestDB.clearAllData()
        }

        test("NarmestelederTable mapping matches the database schema") {
            transaction(TestDB.exposedDatabase) {
                checkMappingConsistence(NarmestelederTable, withLogs = true) shouldBe emptyList()
            }
        }

        context("NarmestelederTable.upsertRelasjon") {
            test("inserts every field of a new relation") {
                val relasjon = relasjon()

                upsert(relasjon)

                val row = rows(relasjon.narmestelederId).single()
                row.toRelasjon() shouldBe relasjon
            }

            test("on conflict updates mutable fields and keeps identity, fnr and created") {
                val original = relasjon()
                upsert(original)
                val before = rows(original.narmestelederId).single()

                val replayed = relasjon(narmestelederId = original.narmestelederId).copy(
                    aktivFom = original.aktivFom.minusDays(1),
                    aktivTom = LocalDate.of(2025, 1, 31),
                    arbeidsgiverForskutterer = false,
                )
                upsert(replayed)

                val after = rows(original.narmestelederId).single()
                after[NarmestelederTable.id] shouldBe before[NarmestelederTable.id]
                after[NarmestelederTable.created].toInstant() shouldBe before[NarmestelederTable.created].toInstant()
                after.toRelasjon() shouldBe replayed.copy(
                    sykmeldtFnr = original.sykmeldtFnr,
                    narmestelederFnr = original.narmestelederFnr,
                )
            }

            test("on conflict clears nullable fields") {
                val original = relasjon(aktivTom = LocalDate.of(2024, 12, 31), arbeidsgiverForskutterer = true)
                upsert(original)

                upsert(original.copy(aktivTom = null, arbeidsgiverForskutterer = null))

                val row = rows(original.narmestelederId).single()
                row[NarmestelederTable.aktivTom] shouldBe null
                row[NarmestelederTable.arbeidsgiverForskutterer] shouldBe null
            }
        }

        test("rejects a relation whose employee or manager fnr is not a person ident") {
            val relasjon = relasjon()

            assertSoftly {
                listOf(relasjon.narmestelederFnr, relasjon.sykmeldtFnr).forEach { onlyRegistered ->
                    shouldThrow<ExposedSQLException> {
                        upsertWithPersons(relasjon, listOf(onlyRegistered))
                    }.sqlState shouldBe FOREIGN_KEY_VIOLATION
                }
            }
        }
    })

private const val FOREIGN_KEY_VIOLATION = "23503"

private fun relasjon(
    narmestelederId: UUID = UUID.randomUUID(),
    aktivTom: LocalDate? = null,
    arbeidsgiverForskutterer: Boolean? = true,
) = NarmestelederrelasjonUpsert(
    narmestelederId = narmestelederId,
    sykmeldtFnr = PersonalIdentificationNumber(faker.fnr()),
    orgnummer = OrganizationNumber(faker.orgnummer()),
    narmestelederFnr = PersonalIdentificationNumber(faker.fnr()),
    narmestelederTelefonnummer = faker.mobilnummer(),
    narmestelederEpost = faker.email(),
    aktivFom = LocalDate.of(2024, 1, 1),
    aktivTom = aktivTom,
    arbeidsgiverForskutterer = arbeidsgiverForskutterer,
)

private fun upsert(relasjon: NarmestelederrelasjonUpsert) = upsertWithPersons(relasjon, listOf(relasjon.sykmeldtFnr, relasjon.narmestelederFnr))

/** Registers only [persons] before the upsert, so a test can leave a relation fnr without a person. */
private fun upsertWithPersons(relasjon: NarmestelederrelasjonUpsert, persons: List<PersonalIdentificationNumber>) = transaction(TestDB.exposedDatabase) {
    maxAttempts = 1
    registerPersons(*persons.map(PersonalIdentificationNumber::value).toTypedArray())
    NarmestelederTable.upsertRelasjon(relasjon)
}

private fun rows(narmestelederId: UUID): List<ResultRow> = transaction(TestDB.exposedDatabase) {
    NarmestelederTable.selectAll().where { NarmestelederTable.narmestelederId eq narmestelederId }.toList()
}

private fun ResultRow.toRelasjon() = NarmestelederrelasjonUpsert(
    narmestelederId = this[NarmestelederTable.narmestelederId],
    sykmeldtFnr = PersonalIdentificationNumber(this[NarmestelederTable.sykmeldtFnr]),
    orgnummer = OrganizationNumber(this[NarmestelederTable.orgnummer]),
    narmestelederFnr = PersonalIdentificationNumber(this[NarmestelederTable.narmestelederFnr]),
    narmestelederTelefonnummer = this[NarmestelederTable.narmestelederTelefonnummer],
    narmestelederEpost = this[NarmestelederTable.narmestelederEpost],
    aktivFom = this[NarmestelederTable.aktivFom].withOffsetSameInstant(ZoneOffset.UTC).toLocalDate(),
    aktivTom = this[NarmestelederTable.aktivTom]?.withOffsetSameInstant(ZoneOffset.UTC)?.toLocalDate(),
    arbeidsgiverForskutterer = this[NarmestelederTable.arbeidsgiverForskutterer],
)

package no.nav.syfo.bootstrap

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.insertPerson
import no.nav.syfo.narmestelederrelasjon.application.leesah.validated
import no.nav.syfo.narmestelederrelasjon.infrastructure.ExposedLeesahNarmestelederrelasjonRepository
import no.nav.syfo.narmestelederrelasjon.infrastructure.NarmestelederTable
import no.nav.syfo.narmestelederrelasjon.infrastructure.kafka.narmestelederLeesahKafkaMessage
import no.nav.syfo.person.infrastructure.ExposedPersonRegistration
import no.nav.syfo.person.infrastructure.PersonIdentificationTable
import no.nav.syfo.person.infrastructure.PersonStatus
import no.nav.syfo.person.infrastructure.PersonTable
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/** Covers the production pairing of the two modules' adapters, which each module tests only with the other faked. */
class LeesahPersonRegistrationWiringTest :
    FunSpec({
        beforeTest {
            TestDB.clearAllData()
        }

        test("stores every relation and registers missing persons as pending with their ident in one call") {
            val repository = ExposedLeesahNarmestelederrelasjonRepository(TestDB.exposedDatabase, ExposedPersonRegistration())
            val (existing, missing) = faker.distinctFnrs(2)
            val first = narmestelederLeesahKafkaMessage().copy(fnr = existing, narmesteLederFnr = missing).toLeesahNarmestelederrelasjon().validated()
            val second = narmestelederLeesahKafkaMessage().copy(fnr = missing, narmesteLederFnr = existing).toLeesahNarmestelederrelasjon().validated()
            insertPerson(existing, status = PersonStatus.ENRICHED)

            repository.upsertAll(listOf(first, second), listOf(existing, missing).map(::PersonalIdentificationNumber))

            transaction(TestDB.exposedDatabase) {
                assertSoftly {
                    NarmestelederTable.selectAll().map { it[NarmestelederTable.narmestelederId] }.toSet() shouldBe
                        setOf(first.narmestelederId, second.narmestelederId)
                    PersonTable.selectAll().associate { it[PersonTable.fnr] to PersonStatus.valueOf(it[PersonTable.status]) } shouldBe mapOf(
                        existing to PersonStatus.ENRICHED,
                        missing to PersonStatus.PENDING,
                    )
                    PersonIdentificationTable.selectAll().map { it[PersonIdentificationTable.fnr] }.toSet() shouldBe
                        setOf(existing, missing)
                }
            }
        }

        test("rolls back the registered persons and the stored relations when a relation write fails") {
            val repository = ExposedLeesahNarmestelederrelasjonRepository(TestDB.exposedDatabase, ExposedPersonRegistration())
            val stored = narmestelederLeesahKafkaMessage().toLeesahNarmestelederrelasjon().validated()
            val tooLongPhoneNumber = narmestelederLeesahKafkaMessage().toLeesahNarmestelederrelasjon().validated()
                .copy(narmestelederTelefonnummer = "1".repeat(256))

            val relasjoner = listOf(stored, tooLongPhoneNumber)
            val persons = relasjoner.flatMap { listOf(it.sykmeldtFnr, it.narmestelederFnr) }.distinct()

            shouldThrow<IllegalArgumentException> {
                repository.upsertAll(relasjoner, persons)
            }

            transaction(TestDB.exposedDatabase) {
                assertSoftly {
                    NarmestelederTable.selectAll().count() shouldBe 0
                    PersonTable.selectAll().count() shouldBe 0
                    PersonIdentificationTable.selectAll().count() shouldBe 0
                }
            }
        }
    })

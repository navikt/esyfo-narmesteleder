package no.nav.syfo.bootstrap

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.insertPerson
import no.nav.syfo.narmestelederrelasjon.application.leesah.validated
import no.nav.syfo.narmestelederrelasjon.infrastructure.ExposedLeesahNarmestelederrelasjonRepository
import no.nav.syfo.narmestelederrelasjon.infrastructure.NarmestelederTable
import no.nav.syfo.narmestelederrelasjon.infrastructure.kafka.narmestelederLeesahKafkaMessage
import no.nav.syfo.person.application.PersonRegistration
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
            val first = narmestelederLeesahKafkaMessage().toLeesahNarmestelederrelasjon().validated()
            val second = narmestelederLeesahKafkaMessage().toLeesahNarmestelederrelasjon().validated()
            insertPerson("12345678901", status = "ACTIVE")

            repository.upsertAll(listOf(first, second), listOf("12345678901", "10987654321").map(::PersonalIdentificationNumber))

            transaction(TestDB.exposedDatabase) {
                assertSoftly {
                    NarmestelederTable.selectAll().map { it[NarmestelederTable.narmestelederId] }.toSet() shouldBe
                        setOf(first.narmestelederId, second.narmestelederId)
                    PersonTable.selectAll().associate { it[PersonTable.fnr] to it[PersonTable.status] } shouldBe mapOf(
                        "12345678901" to "ACTIVE",
                        "10987654321" to PersonStatus.PENDING.name,
                    )
                    PersonIdentificationTable.selectAll().map { it[PersonIdentificationTable.fnr] }.toSet() shouldBe
                        setOf("12345678901", "10987654321")
                }
            }
        }

        test("rolls back the registered persons together with the relations when the transaction fails") {
            val registerThenFail = PersonRegistration { persons ->
                ExposedPersonRegistration().registerMissing(persons)
                throw FailureAfterRegistration()
            }
            val repository = ExposedLeesahNarmestelederrelasjonRepository(TestDB.exposedDatabase, registerThenFail)
            val relation = narmestelederLeesahKafkaMessage().toLeesahNarmestelederrelasjon().validated()

            shouldThrow<FailureAfterRegistration> {
                repository.upsertAll(listOf(relation), listOf(PersonalIdentificationNumber("10987654321")))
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

private class FailureAfterRegistration : RuntimeException()

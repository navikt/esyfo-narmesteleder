package no.nav.syfo.narmestelederrelasjon.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.leesah.validated
import no.nav.syfo.narmestelederrelasjon.infrastructure.kafka.narmestelederLeesahKafkaMessage
import no.nav.syfo.person.application.PersonRegistration
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

class ExposedLeesahNarmestelederrelasjonRepositoryTest :
    FunSpec({
        beforeTest {
            TestDB.clearAllData()
        }

        test("stores every relation and registers the persons in one call") {
            val registration = RecordingPersonRegistration()
            val repository = ExposedLeesahNarmestelederrelasjonRepository(TestDB.exposedDatabase, registration)
            val first = narmestelederLeesahKafkaMessage().toLeesahNarmestelederrelasjon().validated()
            val second = narmestelederLeesahKafkaMessage().toLeesahNarmestelederrelasjon().validated()
            val persons = listOf("12345678901", "10987654321").map(::PersonalIdentificationNumber)

            repository.upsertAll(listOf(first, second), persons)

            assertSoftly {
                storedRelationIds() shouldBe setOf(first.narmestelederId, second.narmestelederId)
                registration.registered shouldBe listOf(persons)
            }
        }

        test("stores no relation when the person registration fails") {
            val repository = ExposedLeesahNarmestelederrelasjonRepository(TestDB.exposedDatabase) { throw RegistrationFailed() }
            val relation = narmestelederLeesahKafkaMessage().toLeesahNarmestelederrelasjon().validated()

            shouldThrow<RegistrationFailed> {
                repository.upsertAll(listOf(relation), listOf(PersonalIdentificationNumber("12345678901")))
            }

            storedRelationIds().shouldBeEmpty()
        }
    })

private class RecordingPersonRegistration : PersonRegistration {
    val registered = mutableListOf<Collection<PersonalIdentificationNumber>>()

    override fun registerMissing(personIdents: Collection<PersonalIdentificationNumber>) {
        registered += personIdents
    }
}

private class RegistrationFailed : RuntimeException()

private fun storedRelationIds() = transaction(TestDB.exposedDatabase) {
    NarmestelederTable.selectAll().map { it[NarmestelederTable.narmestelederId] }.toSet()
}

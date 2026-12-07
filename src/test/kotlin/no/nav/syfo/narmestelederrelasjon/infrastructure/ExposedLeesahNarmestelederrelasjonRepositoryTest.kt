package no.nav.syfo.narmestelederrelasjon.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederrelasjon.application.leesah.validated
import no.nav.syfo.narmestelederrelasjon.infrastructure.kafka.narmestelederLeesahKafkaMessage
import no.nav.syfo.person.application.PersonRegistration
import no.nav.syfo.registerPersons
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
            val persons = listOf(first, second).flatMap { listOf(it.sykmeldtFnr, it.narmestelederFnr) }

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
                repository.upsertAll(listOf(relation), listOf(PersonalIdentificationNumber(faker.fnr())))
            }

            storedRelationIds().shouldBeEmpty()
        }
    })

/** Records each call and registers the persons for real, so the relations can reference them. */
private class RecordingPersonRegistration : PersonRegistration {
    val registered = mutableListOf<Collection<PersonalIdentificationNumber>>()

    override fun registerMissing(personIdents: Collection<PersonalIdentificationNumber>) {
        registered += personIdents
        registerPersons(*personIdents.map(PersonalIdentificationNumber::value).toTypedArray())
    }
}

private class RegistrationFailed : RuntimeException()

private fun storedRelationIds() = transaction(TestDB.exposedDatabase) {
    NarmestelederTable.selectAll().map { it[NarmestelederTable.narmestelederId] }.toSet()
}

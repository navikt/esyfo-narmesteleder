package no.nav.syfo.person.infrastructure

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.insertPerson
import org.jetbrains.exposed.v1.jdbc.SchemaUtils.checkMappingConsistence
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

class ExposedPersonRegistrationTest :
    FunSpec({
        val registration = ExposedPersonRegistration()

        beforeTest {
            TestDB.clearAllData()
        }

        test("PersonTable mapping matches the database schema") {
            transaction(TestDB.exposedDatabase) {
                checkMappingConsistence(PersonTable, withLogs = true) shouldBe emptyList()
            }
        }

        test("registers each new fnr once as pending without names") {
            registerMissing(registration, listOf("12345678901", "10987654321", "12345678901"))

            persons() shouldBe mapOf(
                "12345678901" to Person(PersonStatus.PENDING.name, fornavn = null),
                "10987654321" to Person(PersonStatus.PENDING.name, fornavn = null),
            )
        }

        test("leaves existing persons untouched and still registers new fnrs") {
            insertPerson("12345678901", status = "ACTIVE", firstName = "Ada")

            registerMissing(registration, listOf("12345678901", "10987654321"))

            persons() shouldBe mapOf(
                "12345678901" to Person("ACTIVE", fornavn = "Ada"),
                "10987654321" to Person(PersonStatus.PENDING.name, fornavn = null),
            )
        }

        test("does nothing for an empty list") {
            registerMissing(registration, emptyList())

            persons() shouldBe emptyMap()
        }

        test("rolls back with the caller's transaction") {
            shouldThrow<CallerFailed> {
                transaction(TestDB.exposedDatabase) {
                    registration.registerMissing(listOf(PersonalIdentificationNumber("12345678901")))
                    throw CallerFailed()
                }
            }

            persons() shouldBe emptyMap()
        }

        test("fails outside a transaction instead of committing on its own") {
            shouldThrow<IllegalStateException> {
                registration.registerMissing(listOf(PersonalIdentificationNumber("12345678901")))
            }

            persons() shouldBe emptyMap()
        }
    })

private class CallerFailed : RuntimeException()

private data class Person(val status: String, val fornavn: String?)

private fun registerMissing(registration: ExposedPersonRegistration, fnrs: List<String>) = transaction(TestDB.exposedDatabase) {
    registration.registerMissing(fnrs.map(::PersonalIdentificationNumber))
}

private fun persons(): Map<String, Person> = transaction(TestDB.exposedDatabase) {
    PersonTable.selectAll().associate { it[PersonTable.fnr] to Person(it[PersonTable.status], it[PersonTable.fornavn]) }
}

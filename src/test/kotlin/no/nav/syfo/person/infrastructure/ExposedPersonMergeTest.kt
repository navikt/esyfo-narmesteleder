package no.nav.syfo.person.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import no.nav.syfo.TestDB
import no.nav.syfo.changeFnr
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.insertPerson
import no.nav.syfo.person.application.PersonIdentifierSetEvent
import no.nav.syfo.person.application.PersonMergeResult
import no.nav.syfo.person.domain.PersonalIdentificationNumberSet
import no.nav.syfo.person.domain.RegisteredIdentifier
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.sql.Connection
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ExposedPersonMergeTest :
    FunSpec({
        val merge = ExposedPersonMerge(TestDB.exposedDatabase)

        beforeTest { TestDB.clearAllData() }

        test("a new fnr and a later current-ident flip both keep the enriched person's details") {
            val old = faker.dnummer()
            val current = faker.fnr()
            val person = insertPerson(old, firstName = "Ada")

            for ((offset, currentFnr, historical) in listOf(Triple(17L, current, old), Triple(18L, old, current))) {
                merge.apply(listOf(event(offset, currentFnr, historical))) shouldBe PersonMergeResult(applied = 1)
                val state = snapshot()
                state.groups() shouldBe mapOf(currentFnr to setOf(old, current))
                val target = state.persons.getValue(person)
                target.first shouldBe "Ada"
                target.status shouldBe PersonStatus.ENRICHED.name
                target.identEventOffset shouldBe offset
            }
        }

        test("empty, unknown, unchanged and stale events leave both tables untouched") {
            val (a, b, unknown) = faker.distinctFnrs(3)
            insertPerson(a)
            val seed = snapshot()
            merge.apply(emptyList()) shouldBe PersonMergeResult()
            merge.apply(listOf(event(7, unknown))) shouldBe PersonMergeResult(unknown = 1)
            merge.apply(listOf(event(8, a))) shouldBe PersonMergeResult(unchanged = 1)
            snapshot() shouldBe seed

            merge.apply(listOf(event(10, a, b))) shouldBe PersonMergeResult(applied = 1)
            val before = snapshot()
            merge.apply(listOf(event(9, unknown, a), event(10, a, b), event(11, unknown), event(12, a, b))) shouldBe
                PersonMergeResult(stale = 2, unknown = 1, unchanged = 1)
            snapshot() shouldBe before
        }

        test("events are processed by offset so later events can use idents added earlier in the batch") {
            val (old, next, newest) = faker.distinctFnrs(3)
            val person = insertPerson(old, status = PersonStatus.NOT_FOUND)
            merge.apply(listOf(event(3, newest, next), event(2, next, old))) shouldBe
                PersonMergeResult(applied = 2, splits = 1, personsCreated = 1)
            val state = snapshot()
            state.groups() shouldBe mapOf(newest to setOf(newest, next), old to setOf(old))
            state.persons.getValue(person).status shouldBe PersonStatus.PENDING.name
        }

        test("a new fnr reopens enrichment for NOT_FOUND and a merge with a lower offset is skipped") {
            val (oldest, missing, current) = faker.distinctFnrs(3)
            insertPerson(oldest)
            val target = insertPerson(missing, status = PersonStatus.NOT_FOUND)
            merge.apply(listOf(event(20, current, missing))) shouldBe PersonMergeResult(applied = 1)
            val before = snapshot()
            before.persons.getValue(target).status shouldBe PersonStatus.PENDING.name
            merge.apply(listOf(event(19, oldest, missing))) shouldBe PersonMergeResult(stale = 1)
            snapshot() shouldBe before
        }

        test("a merge and split in one event separates a non-target leftover and clears all person details") {
            val (a, b, leftover) = faker.distinctFnrs(3)
            val target = insertPerson(
                a,
                firstName = "Ada",
                middleName = "Marie",
                lastName = "Hansen",
                birthDate = faker.birthday(),
            )
            val other = insertPerson(leftover, firstName = "Ola")
            changeFnr(other, b)

            merge.apply(listOf(event(42, a, b))) shouldBe
                PersonMergeResult(applied = 1, merges = 1, splits = 1, personsCreated = 1, personsDeleted = 1)
            val state = snapshot()
            state.groups() shouldBe mapOf(a to setOf(a, b), leftover to setOf(leftover))
            state.idents.getValue(a).owner shouldBe target
            (other in state.persons) shouldBe false
            state.persons.values.forEach { it.shouldBeClearedAt(42) }
        }

        listOf(true, false).forEach { singletonFirst ->
            test("split corrections restore both groups with the singleton record ${if (singletonFirst) "first" else "last"}") {
                val (a, b, singleton) = faker.distinctFnrs(3)
                val original = insertPerson(b, firstName = "Ada", lastName = "Hansen", birthDate = faker.birthday())
                changeFnr(original, a)
                insertPerson(singleton, firstName = "Ola")
                val before = snapshot()
                merge.apply(listOf(event(100, a, b, singleton))) shouldBe
                    PersonMergeResult(applied = 1, merges = 1, personsDeleted = 1)
                val merged = snapshot()
                merged.idents.getValue(a) shouldBe before.idents.getValue(a)
                merged.idents.getValue(b) shouldBe before.idents.getValue(b)
                val mergedPerson = merged.persons.getValue(original)
                mergedPerson shouldBe before.persons.getValue(original).copy(
                    identEventOffset = 100,
                    updated = mergedPerson.updated,
                )

                if (singletonFirst) {
                    merge.apply(listOf(event(110, singleton))) shouldBe
                        PersonMergeResult(applied = 1, splits = 1, personsCreated = 2)
                    snapshot().persons.values.forEach { it.shouldBeClearedAt(110) }
                    merge.apply(listOf(event(111, a, b))) shouldBe
                        PersonMergeResult(applied = 1, merges = 1, personsDeleted = 1)
                } else {
                    merge.apply(listOf(event(110, a, b), event(111, singleton))) shouldBe
                        PersonMergeResult(applied = 1, splits = 1, personsCreated = 1, unchanged = 1)
                }
                val state = snapshot()
                state.groups() shouldBe mapOf(a to setOf(a, b), singleton to setOf(singleton))
                state.idents.getValue(if (singletonFirst) singleton else a).owner shouldBe original
                state.persons.getValue(state.idents.getValue(singleton).owner).shouldBeClearedAt(110)
                state.persons.getValue(state.idents.getValue(a).owner).shouldBeClearedAt(if (singletonFirst) 111 else 110)
            }
        }

        test("redelivery cannot reunite two leftover idents from a committed split") {
            val (a, b, c) = faker.distinctFnrs(3)
            listOf(a, b, c).forEach { insertPerson(it) }
            val batch = listOf(event(10, b, c), event(11, a, b, c), event(12, a))

            merge.apply(batch) shouldBe
                PersonMergeResult(applied = 3, merges = 2, splits = 1, personsCreated = 2, personsDeleted = 2)
            val committed = snapshot()
            committed.groups() shouldBe mapOf(a to setOf(a), b to setOf(b), c to setOf(c))
            committed.persons.values.forEach { it.shouldBeClearedAt(12) }

            merge.apply(batch) shouldBe PersonMergeResult(stale = 3)
            merge.apply(batch.takeLast(1)) shouldBe PersonMergeResult(stale = 1)
            snapshot() shouldBe committed
        }

        test("an ident whose owner changes during the lock wait is processed in a fresh transaction") {
            val (moved, stayed, resident) = faker.distinctFnrs(3)
            val original = insertPerson(moved)
            changeFnr(original, stayed)
            val replacement = insertPerson(resident)

            coroutineScope {
                val locked = CompletableDeferred<Unit>()
                val release = CountDownLatch(1)
                val writer = async(Dispatchers.IO) {
                    transaction(TestDB.exposedDatabase) {
                        PersonTable.selectAll().where { PersonTable.id eq original }.forUpdate().single()
                        locked.complete(Unit)
                        check(release.await(10, TimeUnit.SECONDS))
                        PersonIdentificationTable.update({ PersonIdentificationTable.fnr eq moved }) {
                            it[personId] = replacement
                            it[isCurrent] = false
                        }
                    }
                }
                locked.await()
                val batch = async(Dispatchers.IO) { merge.apply(listOf(event(7, moved))) }
                val firstAttempt = try {
                    awaitTransactionWaitingForLock()
                } finally {
                    release.countDown()
                }
                writer.await()
                batch.await() shouldBe PersonMergeResult(applied = 1, splits = 1, personsCreated = 1)

                val state = snapshot()
                state.groups() shouldBe mapOf(moved to setOf(moved), resident to setOf(resident), stayed to setOf(stayed))
                state.idents.getValue(moved).owner shouldBe replacement
                // The update trigger uses now(), PostgreSQL's transaction start time.
                state.persons.getValue(replacement).updated.isAfter(firstAttempt) shouldBe true
            }
        }

        test("a registration that commits an event fnr while the merge waits for it leaves no empty person") {
            val (historical, current) = faker.distinctFnrs(2)
            val target = insertPerson(historical)

            coroutineScope {
                val registered = CompletableDeferred<Unit>()
                val commit = CountDownLatch(1)
                val registration = async(Dispatchers.IO) {
                    transaction(TestDB.exposedDatabase, transactionIsolation = Connection.TRANSACTION_READ_COMMITTED) {
                        maxAttempts = 1
                        ExposedPersonRegistration().registerMissing(listOf(PersonalIdentificationNumber(current)))
                        registered.complete(Unit)
                        check(commit.await(10, TimeUnit.SECONDS))
                    }
                }
                registered.await()
                val batch = async(Dispatchers.IO) { merge.apply(listOf(event(5, current, historical))) }
                try {
                    awaitTransactionWaitingForLock()
                } finally {
                    commit.countDown()
                }
                registration.await()
                val result = batch.await()

                val state = snapshot()
                assertSoftly {
                    result shouldBe PersonMergeResult(applied = 1, merges = 1, personsDeleted = 1)
                    state.persons.keys shouldBe setOf(target)
                    state.idents.mapValues { (_, ident) -> ident.owner to ident.current } shouldBe mapOf(
                        historical to (target to false),
                        current to (target to true),
                    )
                }
            }
        }

        test("an event owner registered after the batch locked its persons is merged in a fresh transaction") {
            val (first, firstHistorical, second, secondHistorical) = faker.distinctFnrs(4)
            insertPerson(firstHistorical)
            val secondTarget = insertPerson(secondHistorical)
            val readCommitted = Connection.TRANSACTION_READ_COMMITTED

            coroutineScope {
                val held = CompletableDeferred<Unit>()
                val rollBack = CountDownLatch(1)
                // Holds the first event's current fnr, so the batch waits after it has locked its persons.
                val blocker = async(Dispatchers.IO) {
                    transaction(TestDB.exposedDatabase, transactionIsolation = readCommitted) {
                        maxAttempts = 1
                        ExposedPersonRegistration().registerMissing(listOf(PersonalIdentificationNumber(first)))
                        held.complete(Unit)
                        check(rollBack.await(10, TimeUnit.SECONDS))
                        rollback()
                    }
                }
                held.await()
                val batch = async(Dispatchers.IO) {
                    merge.apply(listOf(event(5, first, firstHistorical), event(6, second, secondHistorical)))
                }
                val firstAttempt = try {
                    awaitTransactionWaitingForLock().also {
                        transaction(TestDB.exposedDatabase, transactionIsolation = readCommitted) {
                            ExposedPersonRegistration().registerMissing(listOf(PersonalIdentificationNumber(second)))
                        }
                    }
                } finally {
                    rollBack.countDown()
                }
                blocker.await()
                val result = batch.await()

                val state = snapshot()
                assertSoftly {
                    result shouldBe PersonMergeResult(applied = 2, merges = 1, personsDeleted = 1)
                    state.groups() shouldBe mapOf(first to setOf(first, firstHistorical), second to setOf(second, secondHistorical))
                    state.idents.getValue(second).owner shouldBe secondTarget
                    // The update trigger uses now(), PostgreSQL's transaction start time.
                    state.persons.getValue(secondTarget).updated.isAfter(firstAttempt) shouldBe true
                }
            }
        }
    })

/** A `pdl.aktor-v2` identifier set at [offset] with [current] as its current fnr. */
internal fun event(offset: Long, current: String, vararg historical: String): PersonIdentifierSetEvent {
    val resolution = PersonalIdentificationNumberSet.resolve(
        listOf(RegisteredIdentifier(current, historical = false)) + historical.map { RegisteredIdentifier(it, historical = true) },
    ) as PersonalIdentificationNumberSet.Resolution.Resolved
    return PersonIdentifierSetEvent(resolution.set, offset)
}

private data class StoredIdent(val owner: UUID, val current: Boolean, val updated: OffsetDateTime)

private data class Person(
    val status: String,
    val first: String?,
    val middle: String?,
    val last: String?,
    val birthDate: LocalDate?,
    val identEventOffset: Long?,
    val updated: OffsetDateTime,
)

private fun Person.shouldBeClearedAt(offset: Long) {
    this shouldBe Person(PersonStatus.PENDING.name, null, null, null, null, offset, updated)
}

private data class Register(val persons: Map<UUID, Person>, val idents: Map<String, StoredIdent>) {
    /** Keyed by the sole current fnr of each person, including persons with no historical fnr. */
    fun groups(): Map<String, Set<String>> = persons.keys.associate { owner ->
        val owned = idents.filterValues { it.owner == owner }
        owned.entries.single { it.value.current }.key to owned.keys
    }
}

private fun snapshot(): Register = transaction(TestDB.exposedDatabase) {
    Register(
        PersonTable.selectAll().associate {
            it[PersonTable.id].value to Person(
                it[PersonTable.status],
                it[PersonTable.fornavn],
                it[PersonTable.mellomnavn],
                it[PersonTable.etternavn],
                it[PersonTable.foedselsdato],
                it[PersonTable.identEventOffset],
                it[PersonTable.updated],
            )
        },
        PersonIdentificationTable.selectAll().associate {
            it[PersonIdentificationTable.fnr] to StoredIdent(
                it[PersonIdentificationTable.personId].value,
                it[PersonIdentificationTable.isCurrent],
                it[PersonIdentificationTable.updated],
            )
        },
    )
}

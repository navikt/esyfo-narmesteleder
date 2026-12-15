package no.nav.syfo.person.infrastructure

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import no.nav.syfo.TestDB
import no.nav.syfo.changeFnr
import no.nav.syfo.faker
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.insertPerson
import no.nav.syfo.person.application.IdentOwnershipSnapshot
import no.nav.syfo.person.application.PersonMergeResult
import no.nav.syfo.person.application.RegisteredPerson
import no.nav.syfo.person.application.SnapshotWriteResult
import no.nav.syfo.removeIdents
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.sql.Connection
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ExposedRelationPersonRepositoryTest :
    FunSpec({
        val repository = ExposedRelationPersonRepository(TestDB.exposedDatabase)
        val merge = ExposedPersonMerge(TestDB.exposedDatabase)
        val ada = RegisteredPerson("Ada", "Augusta", "Lovelace", LocalDate.of(1985, 12, 10))
        val longAgo = OffsetDateTime.of(2020, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)

        beforeTest {
            TestDB.clearAllData()
        }

        fun insertStoredPerson(fnr: String, status: PersonStatus = PersonStatus.PENDING, created: OffsetDateTime = longAgo) = insertPerson(fnr, status = status, firstName = "Old", lastName = "Name", created = created)

        // A person whose current fnr is not the one stored on the person shows that lookups go through person_identification.
        fun insertPersonWithNewFnr(oldFnr: String, newFnr: String, status: PersonStatus = PersonStatus.PENDING) = changeFnr(insertStoredPerson(oldFnr, status), newFnr)

        fun person(ident: String): ResultRow = transaction(TestDB.exposedDatabase) {
            (PersonIdentificationTable innerJoin PersonTable).selectAll().where { PersonIdentificationTable.fnr eq ident }.single()
        }

        suspend fun snapshotOf(fnr: String) = repository.findExisting(listOf(PersonalIdentificationNumber(fnr))).single()

        fun statusAndFirstName(fnr: String): Pair<String, String?> = person(fnr).let { it[PersonTable.status] to it[PersonTable.fornavn] }

        fun idents(vararg fnrs: String): Set<PersonalIdentificationNumber> = fnrs.mapTo(mutableSetOf(), ::PersonalIdentificationNumber)

        fun setIdentityRevision(owner: UUID, revision: Long?) = transaction(TestDB.exposedDatabase) {
            PersonTable.update({ PersonTable.id eq owner }) { it[identEventOffset] = revision }
        }

        test("findPending returns the current ident of the oldest pending persons with an ident, up to the limit") {
            val (withoutIdent, oldFnr, newFnr, enriched, newest) = faker.distinctFnrs(5)
            removeIdents(insertStoredPerson(withoutIdent, created = longAgo.minusDays(2)))
            val changed = insertStoredPerson(oldFnr)
            changeFnr(changed, newFnr)
            insertStoredPerson(enriched, PersonStatus.ENRICHED, created = longAgo.minusDays(1))
            insertStoredPerson(newest, created = longAgo.plusDays(1))

            repository.findPending(1) shouldBe listOf(IdentOwnershipSnapshot(PersonalIdentificationNumber(newFnr), changed, identityRevision = null))
        }

        test("saveEnrichment stores details for enriched persons and only the status for persons not found") {
            val (oldFnr, newFnr, notFound) = faker.distinctFnrs(3)
            insertPersonWithNewFnr(oldFnr, newFnr)
            insertStoredPerson(notFound)

            val result = repository.saveEnrichment(
                enriched = mapOf(snapshotOf(newFnr) to ada),
                notFound = listOf(snapshotOf(notFound)),
            )

            result shouldBe SnapshotWriteResult(saved = setOf(newFnr, notFound).mapTo(mutableSetOf(), ::PersonalIdentificationNumber))
            assertSoftly(person(newFnr)) {
                this[PersonTable.status] shouldBe PersonStatus.ENRICHED.name
                this[PersonTable.fornavn] shouldBe ada.firstName
                this[PersonTable.mellomnavn] shouldBe ada.middleName
                this[PersonTable.etternavn] shouldBe ada.lastName
                this[PersonTable.foedselsdato] shouldBe ada.birthDate
            }
            assertSoftly(person(notFound)) {
                this[PersonTable.status] shouldBe PersonStatus.NOT_FOUND.name
                this[PersonTable.fornavn] shouldBe "Old"
            }
        }

        test("findExisting returns both the old and the new fnr of a person, but not an unknown fnr") {
            val (oldFnr, newFnr, unknown) = faker.distinctFnrs(3)
            insertPersonWithNewFnr(oldFnr, newFnr, status = PersonStatus.NOT_FOUND)

            repository.findExisting(listOf(newFnr, unknown, oldFnr).map(::PersonalIdentificationNumber)).map { it.fnr } shouldContainExactlyInAnyOrder
                listOf(newFnr, oldFnr).map(::PersonalIdentificationNumber)
        }

        test("updateRegisteredDetails updates details and timestamp without changing status and returns updated persons") {
            val (oldFnr, newFnr, unknown) = faker.distinctFnrs(3)
            insertPersonWithNewFnr(oldFnr, newFnr, status = PersonStatus.ENRICHED)
            val updatedBefore = person(newFnr)[PersonTable.updated]
            val unknownSnapshot = IdentOwnershipSnapshot(PersonalIdentificationNumber(unknown), UUID.randomUUID(), identityRevision = null)

            val result = repository.updateRegisteredDetails(mapOf(snapshotOf(newFnr) to ada, unknownSnapshot to ada))

            result shouldBe SnapshotWriteResult(saved = setOf(PersonalIdentificationNumber(newFnr)))
            assertSoftly(person(newFnr)) {
                this[PersonTable.status] shouldBe PersonStatus.ENRICHED.name
                this[PersonTable.fornavn] shouldBe ada.firstName
                this[PersonTable.mellomnavn] shouldBe ada.middleName
                this[PersonTable.etternavn] shouldBe ada.lastName
                this[PersonTable.foedselsdato] shouldBe ada.birthDate
                this[PersonTable.updated] shouldNotBe updatedBefore
            }
        }

        test("saveEnrichment writes nothing for idents whose person was split or merged after the snapshot") {
            val (retained, splitOff, enrichedFnr, mergedAway) = faker.distinctFnrs(4)
            changeFnr(insertStoredPerson(retained), splitOff)
            insertPerson(enrichedFnr, firstName = "Grace")
            insertStoredPerson(mergedAway)
            val snapshots = listOf(splitOff, retained, mergedAway).map { snapshotOf(it) }
            merge.apply(listOf(event(7, retained), event(8, enrichedFnr, mergedAway))) shouldBe
                PersonMergeResult(applied = 2, merges = 1, splits = 1, personsCreated = 1, personsDeleted = 1)

            val result = repository.saveEnrichment(enriched = mapOf(snapshots.first() to ada), notFound = snapshots.drop(1))

            result shouldBe SnapshotWriteResult(discarded = idents(splitOff, retained, mergedAway))
            listOf(splitOff, retained, mergedAway).associateWith(::statusAndFirstName) shouldBe mapOf(
                splitOff to (PersonStatus.PENDING.name to null),
                retained to (PersonStatus.PENDING.name to null),
                mergedAway to (PersonStatus.ENRICHED.name to "Grace"),
            )
        }

        listOf<Triple<Long?, Long?, Boolean>>(
            Triple(null, null, true),
            Triple(null, 7, false),
            Triple(7, null, false),
            Triple(7, 7, true),
        ).forEach { (before, after, writes) ->
            test("updateRegisteredDetails ${if (writes) "writes" else "discards"} when the identity revision goes from $before to $after") {
                val fnr = faker.fnr()
                val owner = insertStoredPerson(fnr, PersonStatus.ENRICHED)
                setIdentityRevision(owner, before)
                val snapshot = snapshotOf(fnr)
                setIdentityRevision(owner, after)

                val result = repository.updateRegisteredDetails(mapOf(snapshot to ada))

                result shouldBe if (writes) SnapshotWriteResult(saved = idents(fnr)) else SnapshotWriteResult(discarded = idents(fnr))
                person(fnr)[PersonTable.fornavn] shouldBe if (writes) ada.firstName else "Old"
            }
        }

        test("updateRegisteredDetails writes unaffected persons, discards split-off idents and skips idents that no longer exist") {
            val (unaffected, retained, splitOff, removed) = faker.distinctFnrs(4)
            insertStoredPerson(unaffected, PersonStatus.ENRICHED)
            changeFnr(insertStoredPerson(retained, PersonStatus.ENRICHED), splitOff)
            val removedOwner = insertStoredPerson(removed, PersonStatus.ENRICHED)
            val snapshots = listOf(unaffected, splitOff, removed).map { snapshotOf(it) }
            merge.apply(listOf(event(7, retained))) shouldBe PersonMergeResult(applied = 1, splits = 1, personsCreated = 1)
            removeIdents(removedOwner)

            val result = repository.updateRegisteredDetails(snapshots.associateWith { ada })

            result shouldBe SnapshotWriteResult(saved = idents(unaffected), discarded = idents(splitOff))
            listOf(unaffected, splitOff, retained).associateWith(::statusAndFirstName) shouldBe mapOf(
                unaffected to (PersonStatus.ENRICHED.name to ada.firstName),
                splitOff to (PersonStatus.PENDING.name to null),
                retained to (PersonStatus.PENDING.name to null),
            )
        }

        test("a write waiting behind an uncommitted split is retried, discarding the stale result and saving the rest") {
            val (retained, splitOff, other) = faker.distinctFnrs(3)
            changeFnr(insertStoredPerson(retained), splitOff)
            insertStoredPerson(other)
            val snapshots = listOf(splitOff, other).map { snapshotOf(it) }
            // TestDB.exposedDatabase connects by URL, so Exposed runs it at READ COMMITTED. Production connects through
            // the Hikari pool and inherits its REPEATABLE READ, which this writer reproduces with the default retries.
            val writerDatabase = Database.connect(
                getNewConnection = { TestDB.database.connection },
                databaseConfig = DatabaseConfig { defaultIsolationLevel = Connection.TRANSACTION_REPEATABLE_READ },
            )
            val writer = ExposedRelationPersonRepository(writerDatabase)

            try {
                coroutineScope {
                    val splitting = CompletableDeferred<Unit>()
                    val release = CountDownLatch(1)
                    val split = async(Dispatchers.IO) {
                        // The merge joins this transaction, so the split stays uncommitted until it is released.
                        suspendTransaction(TestDB.exposedDatabase, transactionIsolation = Connection.TRANSACTION_READ_COMMITTED) {
                            merge.apply(listOf(event(7, retained))) shouldBe PersonMergeResult(applied = 1, splits = 1, personsCreated = 1)
                            splitting.complete(Unit)
                            check(release.await(10, TimeUnit.SECONDS))
                        }
                    }
                    splitting.await()
                    val write = async(Dispatchers.IO) { writer.saveEnrichment(snapshots.associateWith { ada }, emptyList()) }
                    val firstAttempt = try {
                        awaitTransactionWaitingForLock()
                    } finally {
                        release.countDown()
                    }
                    split.await()

                    write.await() shouldBe SnapshotWriteResult(saved = idents(other), discarded = idents(splitOff))
                    // The update trigger uses now(), PostgreSQL's transaction start time, so the save came from a retry.
                    person(other)[PersonTable.updated].isAfter(firstAttempt) shouldBe true
                }
            } finally {
                TransactionManager.closeAndUnregister(writerDatabase)
            }
            listOf(splitOff, retained, other).associateWith(::statusAndFirstName) shouldBe mapOf(
                splitOff to (PersonStatus.PENDING.name to null),
                retained to (PersonStatus.PENDING.name to null),
                other to (PersonStatus.ENRICHED.name to ada.firstName),
            )
        }
    })

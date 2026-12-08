package no.nav.syfo.narmestelederbehov.application

import ch.qos.logback.classic.Level
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import no.nav.syfo.faker
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.narmestelederbehov.domain.Employee
import no.nav.syfo.narmestelederbehov.domain.NarmestelederbehovId
import no.nav.syfo.platform.observability.withProductionLogs
import java.util.UUID

private val EMPLOYEE = Employee(PersonalIdentificationNumber(faker.fnr()), OrganizationNumber(faker.orgnummer()))
private val WITH_DIALOG = NarmestelederbehovId(UUID.fromString("00000000-0000-0000-0000-000000000001"))
private val WITHOUT_DIALOG = NarmestelederbehovId(UUID.fromString("00000000-0000-0000-0000-000000000002"))
private val DIALOG_ID = UUID.fromString("00000000-0000-0000-0000-0000000000d1")

class FulfillNarmestelederbehovFromLeesahUseCaseTest :
    FunSpec({
        test("fulfills every open behov without performing dialog delivery") {
            val effects = mutableListOf<String>()
            val repository = LeesahBehovRepository(
                effects,
                openBehov = listOf(WITH_DIALOG, WITHOUT_DIALOG),
                dialogIds = mapOf(WITH_DIALOG to DIALOG_ID, WITHOUT_DIALOG to null),
            )

            useCase(effects, repository).execute(EMPLOYEE)

            effects shouldBe listOf(
                "find",
                "fulfilled:$WITH_DIALOG",
                "metric",
                "fulfilled:$WITHOUT_DIALOG",
                "metric",
            )
        }

        test("looks up open behov for the employee in the message") {
            val repository = LeesahBehovRepository()

            useCase(mutableListOf(), repository).execute(EMPLOYEE)

            repository.requestedEmployee shouldBe EMPLOYEE
        }

        test("does nothing when the employee has no open behov") {
            val effects = mutableListOf<String>()

            useCase(effects, LeesahBehovRepository(effects)).execute(EMPLOYEE)

            effects shouldBe listOf("find")
        }

        test("skips a behov that disappeared before it was fulfilled") {
            val effects = mutableListOf<String>()
            val repository = LeesahBehovRepository(effects, openBehov = listOf(WITH_DIALOG), missing = setOf(WITH_DIALOG))

            useCase(effects, repository).execute(EMPLOYEE)

            effects shouldBe listOf("find", "fulfilled:$WITH_DIALOG")
        }

        test("logs pending completion for known dialogs without claiming delivery succeeded") {
            val effects = mutableListOf<String>()
            val repository = LeesahBehovRepository(
                effects,
                openBehov = listOf(WITH_DIALOG, WITHOUT_DIALOG),
                dialogIds = mapOf(WITH_DIALOG to DIALOG_ID, WITHOUT_DIALOG to null),
            )

            withProductionLogs(FulfillNarmestelederbehovFromLeesahUseCase::class.java, Level.INFO) { logs ->
                useCase(effects, repository).execute(EMPLOYEE)

                val events = logs.logs.map { it.fields }
                assertSoftly {
                    effects shouldBe listOf("find", "fulfilled:$WITH_DIALOG", "metric", "fulfilled:$WITHOUT_DIALOG", "metric")
                    events.filter { it["event_type"] == "narmestelederbehov_fulfilled_from_leesah" }
                        .map { it["dialogporten_completion"] } shouldBe listOf("PENDING", "NOT_APPLICABLE")
                }
            }
        }

        test("propagates a status save failure so the record is retried") {
            val effects = mutableListOf<String>()
            val repository = LeesahBehovRepository(effects, openBehov = listOf(WITH_DIALOG), fulfillFailure = IllegalStateException("database down"))

            shouldThrow<IllegalStateException> {
                useCase(effects, repository).execute(EMPLOYEE)
            }

            effects shouldBe listOf("find", "fulfilled:$WITH_DIALOG")
        }

        listOf(IllegalStateException("unexpected"), CancellationException("stopping")).forEach { failure ->
            test("propagates ${failure.javaClass.simpleName} from persistence without business logging") {
                val effects = mutableListOf<String>()
                val repository = LeesahBehovRepository(effects, openBehov = listOf(WITH_DIALOG), fulfillFailure = failure)
                withProductionLogs(FulfillNarmestelederbehovFromLeesahUseCase::class.java, Level.INFO) { logs ->
                    val thrown = shouldThrow<Exception> {
                        useCase(effects, repository).execute(EMPLOYEE)
                    }
                    assertSoftly {
                        thrown shouldBe failure
                        effects shouldBe listOf("find", "fulfilled:$WITH_DIALOG")
                        logs.logs shouldBe emptyList()
                    }
                }
            }
        }
    })

private class LeesahBehovRepository(
    private val effects: MutableList<String> = mutableListOf(),
    private val openBehov: List<NarmestelederbehovId> = emptyList(),
    private val dialogIds: Map<NarmestelederbehovId, UUID?> = emptyMap(),
    private val missing: Set<NarmestelederbehovId> = emptySet(),
    private val fulfillFailure: Throwable? = null,
) : FulfillNarmestelederbehovFromLeesahRepository {
    var requestedEmployee: Employee? = null

    override suspend fun findOpenFor(employee: Employee): List<NarmestelederbehovId> {
        effects += "find"
        requestedEmployee = employee
        return openBehov
    }

    override suspend fun markFulfilled(id: NarmestelederbehovId): MarkFulfilledResult {
        effects += "fulfilled:$id"
        fulfillFailure?.let { throw it }
        return if (id in missing) MarkFulfilledResult.Missing else MarkFulfilledResult.Marked(id, dialogIds[id])
    }
}

private fun useCase(
    effects: MutableList<String>,
    repository: FulfillNarmestelederbehovFromLeesahRepository,
) = FulfillNarmestelederbehovFromLeesahUseCase(
    behovRepository = repository,
    metrics = { effects += "metric" },
)

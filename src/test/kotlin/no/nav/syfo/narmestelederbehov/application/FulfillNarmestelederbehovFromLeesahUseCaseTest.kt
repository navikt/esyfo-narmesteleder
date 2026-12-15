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
import no.nav.syfo.integration.pdl.PDL
import no.nav.syfo.narmestelederbehov.domain.Employee
import no.nav.syfo.narmestelederbehov.domain.NarmestelederbehovId
import no.nav.syfo.platform.observability.withProductionLogs
import no.nav.syfo.platform.upstream.UpstreamError
import no.nav.syfo.platform.upstream.UpstreamFailure
import no.nav.syfo.platform.upstream.UpstreamFailureStage
import java.util.UUID

private val EMPLOYEE = Employee(PersonalIdentificationNumber(faker.fnr()), OrganizationNumber(faker.orgnummer()))
private val WITH_DIALOG = NarmestelederbehovId(UUID.fromString("00000000-0000-0000-0000-000000000001"))
private val WITHOUT_DIALOG = NarmestelederbehovId(UUID.fromString("00000000-0000-0000-0000-000000000002"))
private val DIALOG_ID = UUID.fromString("00000000-0000-0000-0000-0000000000d1")
private val PERSON_IDENTS = EmployeeIdents(current = EMPLOYEE.personIdent, all = setOf(EMPLOYEE.personIdent, PersonalIdentificationNumber(faker.fnr())))
private val PDL_FAILURE = UpstreamFailure(PDL, UpstreamFailureStage.RESPONSE, 200, errors = listOf(UpstreamError("server_error")))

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
                "idents",
                "find",
                "fulfilled:$WITH_DIALOG",
                "metric",
                "fulfilled:$WITHOUT_DIALOG",
                "metric",
            )
        }

        test("looks up open behov on every fnr of the person in the message's organization") {
            val repository = LeesahBehovRepository()

            useCase(mutableListOf(), repository).execute(EMPLOYEE)

            repository.requested shouldBe listOf(PERSON_IDENTS to EMPLOYEE.organizationNumber)
        }

        test("matches only the fnr in the message, with a metric, when PDL cannot give the person's fnrs") {
            val effects = mutableListOf<String>()
            val repository = LeesahBehovRepository(effects, openBehov = listOf(WITH_DIALOG))

            useCase(effects, repository, EmployeeIdentsLookupResult.Unavailable(PDL_FAILURE)).execute(EMPLOYEE)

            assertSoftly {
                repository.requested shouldBe listOf(EmployeeIdents.only(EMPLOYEE.personIdent) to EMPLOYEE.organizationNumber)
                effects shouldBe listOf("idents", "metric:idents-fallback", "find", "fulfilled:$WITH_DIALOG", "metric")
            }
        }

        test("does nothing when the person has no open behov in the organization") {
            val effects = mutableListOf<String>()

            useCase(effects, LeesahBehovRepository(effects)).execute(EMPLOYEE)

            effects shouldBe listOf("idents", "find")
        }

        test("skips a behov that disappeared before it was fulfilled") {
            val effects = mutableListOf<String>()
            val repository = LeesahBehovRepository(effects, openBehov = listOf(WITH_DIALOG), missing = setOf(WITH_DIALOG))

            useCase(effects, repository).execute(EMPLOYEE)

            effects shouldBe listOf("idents", "find", "fulfilled:$WITH_DIALOG")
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
                    effects shouldBe listOf("idents", "find", "fulfilled:$WITH_DIALOG", "metric", "fulfilled:$WITHOUT_DIALOG", "metric")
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

            effects shouldBe listOf("idents", "find", "fulfilled:$WITH_DIALOG")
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
                        effects shouldBe listOf("idents", "find", "fulfilled:$WITH_DIALOG")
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
    val requested = mutableListOf<Pair<EmployeeIdents, OrganizationNumber>>()

    override suspend fun findOpenFor(idents: EmployeeIdents, organizationNumber: OrganizationNumber): List<NarmestelederbehovId> {
        effects += "find"
        requested += idents to organizationNumber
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
    identsResult: EmployeeIdentsLookupResult = EmployeeIdentsLookupResult.Found(PERSON_IDENTS),
) = FulfillNarmestelederbehovFromLeesahUseCase(
    behovRepository = repository,
    employeeIdents = { identsResult.also { effects += "idents" } },
    metrics = object : LeesahFulfillmentMetrics {
        override fun recordFulfilled() {
            effects += "metric"
        }

        override fun recordEmployeeIdentsFallback(failure: UpstreamFailure) {
            effects += "metric:idents-fallback"
        }
    },
)

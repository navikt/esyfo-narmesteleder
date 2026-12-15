package no.nav.syfo.narmestelederbehov.application

import no.nav.esyfo.observability.Event
import no.nav.syfo.ident.OrganizationNumber
import no.nav.syfo.narmestelederbehov.domain.Employee
import no.nav.syfo.narmestelederbehov.domain.NarmestelederbehovId
import no.nav.syfo.platform.observability.applicationLogger
import org.slf4j.event.Level

interface FulfillNarmestelederbehovFromLeesahRepository {
    /** Open behov on any of [idents] in the organization. Open statuses are BEHOV_CREATED and DIALOGPORTEN_STATUS_SET_REQUIRES_ATTENTION. */
    suspend fun findOpenFor(idents: EmployeeIdents, organizationNumber: OrganizationNumber): List<NarmestelederbehovId>

    suspend fun markFulfilled(id: NarmestelederbehovId): MarkFulfilledResult
}

/**
 * Fulfills the employee's open behov on all of the person's fnrs when Leesah reports an active narmesteleder
 * registered outside this service. When PDL cannot give the person's fnrs, only the fnr in the message is matched.
 * The repository schedules reconciliation atomically; delivery is owned by the background worker.
 */
class FulfillNarmestelederbehovFromLeesahUseCase(
    private val behovRepository: FulfillNarmestelederbehovFromLeesahRepository,
    private val employeeIdents: EmployeeIdentsLookup,
    private val metrics: LeesahFulfillmentMetrics,
) {
    suspend fun execute(employee: Employee) {
        val idents = employeeIdents.findOrOnly(employee.personIdent, EmployeeIdentsFlow.LEESAH_FULFILLMENT, metrics::recordEmployeeIdentsFallback)
        behovRepository.findOpenFor(idents, employee.organizationNumber).forEach { fulfill(it) }
    }

    private suspend fun fulfill(id: NarmestelederbehovId) {
        when (val marked = behovRepository.markFulfilled(id)) {
            is MarkFulfilledResult.Marked -> {
                metrics.recordFulfilled()
                val completion = if (marked.dialogId == null) DialogportenCompletionAttempt.NotApplicable else DialogportenCompletionAttempt.Pending
                logger.event(fulfilledFromLeesah, FulfilledFromLeesah(id, completion))
            }
            MarkFulfilledResult.Missing -> Unit
        }
    }

    private companion object {
        val logger = applicationLogger(FulfillNarmestelederbehovFromLeesahUseCase::class.java)
    }
}

private data class FulfilledFromLeesah(val id: NarmestelederbehovId, val dialogCompletion: DialogportenCompletionAttempt)

private val fulfilledFromLeesah = Event<FulfilledFromLeesah>(
    name = "narmestelederbehov_fulfilled_from_leesah",
    level = Level.INFO,
    message = "Narmestelederbehov fulfilled after a new narmesteleder was registered on Leesah",
    operation = "fulfill_narmestelederbehov_from_leesah",
    fields = mapOf(
        "behov_id" to { it.id.value.toString() },
        "dialogporten_completion" to {
            when (it.dialogCompletion) {
                DialogportenCompletionAttempt.Pending -> "PENDING"
                DialogportenCompletionAttempt.NotApplicable -> "NOT_APPLICABLE"
            }
        },
    ),
)
